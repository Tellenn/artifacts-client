package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.task.TaskType
import com.tellenn.artifacts.simulation.BattleEngine
import com.tellenn.artifacts.simulation.BattleSimulator
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/** The wire name of a task objective type (as the character payload spells it). */
val TaskType.wireName: String
	get() = when (this) {
		TaskType.MONSTERS -> "monsters"
		TaskType.ITEMS -> "items"
	}

/**
 * The fighter's task cycle: keep the character on a task it can actually
 * fight, grind it out, collect the reward — the whole loop behind the
 * fighter's job.
 *
 * One [work] pass:
 *  1. **task** — a character with no task walks to the nearest tasks master
 *     and accepts one;
 *  2. **sim gate** — before any fight fires, the task's monster is simulated
 *     locally ([BattleSimulator] data + [BattleEngine] batch): a monster the
 *     character cannot beat (win rate below [MIN_WIN_RATE] over
 *     [SIM_BATTLES] battles) is never fought — nor is a non-monsters task,
 *     which is not the fighter's business. Bad draws are canceled (1 tasks
 *     coin) and re-drawn, at most [MAX_DRAWS] per pass; if none is fightable
 *     the pass ends, keeping the last task for the next pass;
 *  3. **fight** — after the gear is on, food is provisioned from the bank
 *     ([ConsumableStockService]), then walk to the monster's tile and fight
 *     until the task is done. Before every fight: below [REST_HP_RATIO] of
 *     max HP the character recovers first ([CombatService.recover] eats
 *     carried food, rests for the remainder);
 *  4. **collect + bank** — walk back to a tasks master, complete the task,
 *     then bank everything (loot, rewards) except the teleport potions,
 *     which are restocked to [ConsumableStockService.TELEPORTS_PER_KIND] of
 *     each kind for the next travel.
 *
 * **High-level: it never calls the game action API itself**, only the
 * low-level services ([MovementService], [TaskService], [CombatService]),
 * [ConsumableStockService] for bank stock, plus the battle simulator stack
 * for the gate.
 */
@Service
class TaskManagementService(
	gameApi: GameApi,
	private val movement: MovementService,
	private val tasks: TaskService,
	private val combat: CombatService,
	private val taskGear: TaskGearService,
	private val stock: ConsumableStockService,
) : HuntFallback {

	private val log = LoggerFactory.getLogger(TaskManagementService::class.java)
	private val simulator = BattleSimulator(gameApi)

	/** One complete fighter pass for [character]; returns its post-bank data. */
	override suspend fun work(character: Character): Character {
		var current = ensureTasked(character)
		repeat(MAX_DRAWS) { draw ->
			if (current.isMonstersTask) {
				// Dress for the fight before any gate or fight fires: better gear
				// can flip an unwinnable task into a winnable one. Runs per draw —
				// a redrawn task gets dressed too, and a re-check after an equip
				// is a cheap no-op.
				current = taskGear.equipFightGear(current, current.task)
				current = stock.provisionFood(current)
			}
			if (isFightable(current)) return finishTask(fightTask(current))
			if (draw == MAX_DRAWS - 1) {
				log.warn(
					"No fightable task after {} draws (last: {} \"{}\") — ending the pass, the task is kept.",
					MAX_DRAWS, current.taskType, current.task,
				)
				return current
			}
			current = redraw(current)
		}
		error("unreachable — the loop always returns")
	}

	/** The character already has a task, or walks to a tasks master and accepts one. */
	private suspend fun ensureTasked(character: Character): Character {
		if (character.hasTask) return character
		val parked = movement.moveToNearest(character, MapContentType.TASKS_MASTER)
		return tasks.new(parked)
	}

	/**
	 * A fightable task: a monsters task whose monster the character beats in
	 * simulation. The gate runs the local engine over [SIM_BATTLES] battles
	 * and demands a [MIN_WIN_RATE] win rate — the simulator's whole point is
	 * that an unwin fight is never attempted.
	 */
	private suspend fun isFightable(character: Character): Boolean {
		if (!character.isMonstersTask) return false
		val data = simulator.fetchBattleData(character.name, character.task)
		val report = BattleEngine.runSimulation(
			character = data.character,
			monster = data.monster,
			potions = data.potions,
			iterations = SIM_BATTLES,
		)
		log.info(
			"Sim gate: {} vs \"{}\" — {}% wins over {} battles (needs >= {}%).",
			character.name, character.task, report.winRate, SIM_BATTLES, MIN_WIN_RATE,
		)
		return report.winRate >= MIN_WIN_RATE
	}

	/** Cancel the current task (1 coin) and draw a new one at the nearest tasks master. */
	private suspend fun redraw(character: Character): Character {
		log.info(
			"{}: the {} task \"{}\" is not for this fighter — canceling and drawing another.",
			character.name, character.taskType, character.task,
		)
		val parked = movement.moveToNearest(character, MapContentType.TASKS_MASTER)
		return tasks.new(tasks.cancel(parked))
	}

	/**
	 * Walk to the task monster's tile and fight until the task is done —
	 * resting first whenever HP falls below [REST_HP_RATIO] of max (a lost
	 * fight leaves the character wounded, so the next iteration rests).
	 */
	private suspend fun fightTask(character: Character): Character {
		var current = movement.moveToNearest(character, contentCode = character.task)
		while (current.taskProgress < current.taskTotal) {
			current = restIfWounded(current)
			current = combat.fight(current)
		}
		return current
	}

	/**
	 * Complete the finished task at a tasks master, then bank everything while
	 * keeping the travel stock: the teleport potions stay in the bag and are
	 * topped back up to [ConsumableStockService.TELEPORTS_PER_KIND] from the bank.
	 */
	private suspend fun finishTask(character: Character): Character {
		val rewarded = tasks.complete(movement.moveToNearest(character, MapContentType.TASKS_MASTER))
		return stock.bankAndRestockTeleports(movement.moveToNearest(rewarded, MapContentType.BANK))
	}

	/** Recover (food, then rest) until the character is back above [REST_HP_RATIO] of max HP. */
	private suspend fun restIfWounded(character: Character): Character {
		var current = character
		while (current.hp < REST_HP_RATIO * current.maxHp) {
			log.info("{} is at {}/{} HP — recovering before the next fight.", current.name, current.hp, current.maxHp)
			current = combat.recover(current)
		}
		return current
	}

	private val Character.hasTask: Boolean get() = task.isNotBlank()
	private val Character.isMonstersTask: Boolean get() = taskType == TaskType.MONSTERS.wireName

	companion object {
		/** Task draws per pass, including a task the character already had. */
		private const val MAX_DRAWS = 3

		/** Battles the sim gate runs; the local engine is cheap and needs no API calls. */
		private const val SIM_BATTLES = 30

		/** Minimum simulated win rate (percent) to accept a fight. */
		private const val MIN_WIN_RATE = 90.0

		/** Below this fraction of max HP, the fighter rests before fighting again. */
		private const val REST_HP_RATIO = 0.55
	}
}
