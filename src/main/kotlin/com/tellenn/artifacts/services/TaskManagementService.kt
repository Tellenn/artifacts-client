package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.SimpleItem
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
 *  1. **task** — a character with no task walks to the monsters tasks master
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
 *     carried food, rests for the remainder), and a bag at the unload
 *     threshold ([InventoryFill]) is banked first (the loot of the fights
 *     fills it, and the game refuses a fight on a full bag with 497);
 *  4. **collect + bank + exchange** — walk back to the monsters tasks master, complete the task,
 *     then bank everything (loot, rewards) except the teleport potions,
 *     which are restocked to [TravelStock.PER_KIND] of each kind for the
 *     next travel (every bank visit restocks them, see [BankService]).
 *     Cloud — and only Cloud — then spends the task coins the doctrine
 *     allows: with enough banked (the exchange price plus a redraw margin)
 *     he trades 6 of them for one random reward at the master
 *     ([TaskExchangeService]), gold-shaped rewards used on the spot, rare
 *     ones banked.
 *
 * **High-level: it never calls the game action API itself**, only the
 * low-level services ([MovementService], [TaskService], [CombatService]),
 * [ConsumableStockService] for bank stock, plus the battle simulator stack
 * for the gate.
 *
 * [train] runs the same cycle bounded to **one kill**: the low-priority hunt
 * (the crafter fills its wait on materials with a fight, and yields back to
 * crafting on the next pass). The task is kept across passes and the bag is
 * banked when it fills.
 */
@Service
class TaskManagementService(
	gameApi: GameApi,
	private val movement: MovementService,
	private val tasks: TaskService,
	private val combat: CombatService,
	private val taskGear: TaskGearService,
	private val stock: ConsumableStockService,
	private val bank: BankService,
	private val exchange: TaskExchangeService,
	/** The shared simulator bean in production; manually built when constructed by hand. */
	private val simulator: BattleSimulator = BattleSimulator(gameApi),
) : HuntFallback {

	private val log = LoggerFactory.getLogger(TaskManagementService::class.java)

	/** One complete fighter pass for [character]; returns its post-bank data. */
	override suspend fun work(character: Character): Character = cycle(character, maxFights = Int.MAX_VALUE)

	/**
	 * Fighter pass with a hook run just before the reward trip of a completed
	 * task: the caller stands its mid-task guard down so a finished task is
	 * always collected first (specs/010-fighter-crew-help).
	 */
	suspend fun work(character: Character, beforeReward: () -> Unit): Character =
		cycle(character, maxFights = Int.MAX_VALUE, beforeReward = beforeReward)

	/**
	 * One bounded kill of the same cycle ([maxFights] = 1): the task is kept
	 * across passes and completed only when the kill ends it. A caller waiting
	 * on something else trains instead of leaving for a whole task pass, and
	 * re-checks its real work on the next pass.
	 */
	override suspend fun train(character: Character): Character = cycle(character, maxFights = 1)

	private suspend fun cycle(character: Character, maxFights: Int, beforeReward: () -> Unit = {}): Character {
		val bounded = maxFights < Int.MAX_VALUE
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
			if (isFightable(current)) {
				var fought = fightTask(current, maxFights)
				if (fought.taskProgress >= fought.taskTotal) {
					beforeReward()
					return finishTask(fought)
				}
				if (bounded && InventoryFill.isNearFull(fought)) {
					// A training stretch spans many passes: keep the bag from
					// filling mid-task (the loot is banked, the task kept).
					fought = movement.moveToNearest(fought, MapContentType.BANK)
					fought = bank.depositAll(fought)
				}
				return fought
			}
			if (draw == MAX_DRAWS - 1) {
				log.warn(
					"No fightable task after {} draws (last: {} \"{}\") — ending the pass, the task is kept.",
					MAX_DRAWS, current.taskType, current.task,
				)
				return current
			}
			current = redraw(current) ?: return current
		}
		error("unreachable — the loop always returns")
	}

	/** The character already has a task, or walks to the monsters tasks master and accepts one. */
	private suspend fun ensureTasked(character: Character): Character {
		if (character.hasTask) return character
		val parked = moveToTasksMaster(character)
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

	/**
	 * Cancel the current task (1 coin) and draw a new one at the monsters tasks
	 * master. Null when the task cannot be cancelled (no tasks coin anywhere)
	 * — the caller keeps the task and ends the pass instead of spinning.
	 */
	private suspend fun redraw(character: Character): Character? {
		log.info(
			"{}: the {} task \"{}\" is not for this fighter — canceling and drawing another.",
			character.name, character.taskType, character.task,
		)
		val parked = moveToTasksMaster(character)
		val cancelled = cancelTask(parked) ?: return null
		return tasks.new(cancelled)
	}

	/**
	 * Cancel the task, fetching a tasks coin first when the bag carries none:
	 * the game rejects the cancel with [MISSING_ITEMS] "Missing
	 * required item(s)" otherwise (the coin is the one required item).
	 */
	internal suspend fun cancelTask(character: Character): Character? = try {
		tasks.cancel(character)
	} catch (failure: GameApiException) {
		if (failure.error?.code != MISSING_ITEMS) throw failure
		val withCoin = ensureTasksCoin(character) ?: return null
		tasks.cancel(withCoin)
	}

	/** The character carrying a tasks coin, withdrawn from the bank when needed; null when none is banked. */
	private suspend fun ensureTasksCoin(character: Character): Character? {
		if (character.inventory.any { it.isOccupied && it.code == TASKS_COIN }) return character
		val banked = bank.contents()[TASKS_COIN] ?: 0
		if (banked <= 0) {
			log.warn("{} needs a tasks coin to cancel the task, but the bank has none.", character.name)
			return null
		}
		var current = movement.moveToNearest(character, MapContentType.BANK)
		current = bank.withdraw(current, listOf(SimpleItem(TASKS_COIN, 1)))
		return moveToTasksMaster(current)
	}

	/**
	 * Walk to the task monster's tile and fight until the task is done —
	 * resting first whenever HP falls below [REST_HP_RATIO] of max (a lost
	 * fight leaves the character wounded, so the next iteration rests).
	 *
	 * A [MONSTER_NOT_FOUND] fight (the monster despawned between the walk and
	 * the fight) re-walks to the nearest tile hosting the task monster and
	 * retries, up to [MAX_MONSTER_MISSES] times, instead of failing the pass
	 * and idling for the whole retry delay.
	 */
	internal suspend fun fightTask(character: Character, maxFights: Int = Int.MAX_VALUE): Character {
		var current = movement.moveToNearest(character, contentCode = character.task)
		var misses = 0
		var fights = 0
		while (current.taskProgress < current.taskTotal && fights < maxFights) {
			current = restIfWounded(current)
			current = unloadIfNearFull(current)
			current = try {
				combat.fight(current)
			} catch (failure: GameApiException) {
				if (failure.error?.code != MONSTER_NOT_FOUND || ++misses > MAX_MONSTER_MISSES) throw failure
				log.info("{}: the task monster is no longer on this tile — walking back to it.", current.name)
				movement.moveToNearest(current, contentCode = current.task)
			}
			fights++
		}
		return current
	}

	/**
	 * Bank the bag before a fight when it reached the unload threshold
	 * ([InventoryFill]): a fight's loot fills it, and the game refuses a
	 * fight on a full bag with 497 "inventory is full" — which used to fail
	 * the whole pass and idle the character for the 10-minute retry, bag
	 * still full, forever. The task is kept and the character walks back to
	 * its monster afterwards.
	 */
	private suspend fun unloadIfNearFull(character: Character): Character {
		if (!InventoryFill.isNearFull(character)) return character
		log.info(
			"{}'s bag is full ({} units) mid-task — banking before the next fight.",
			character.name, InventoryFill.occupied(character),
		)
		var current = movement.moveToNearest(character, MapContentType.BANK)
		current = bank.depositAll(current)
		return movement.moveToNearest(current, contentCode = current.task)
	}

	/**
	 * Complete the finished task at a tasks master, bank everything while
	 * keeping the travel stock: the teleport potions stay in the bag and are
	 * topped back up to [TravelStock.PER_KIND] from the bank (every bank
	 * visit does, see [BankService]). Cloud then runs the task-coin exchange
	 * ([TaskExchangeService] — the doctrine's only coin spend besides
	 * redraws); everyone else is done here.
	 */
	private suspend fun finishTask(character: Character): Character {
		val rewarded = tasks.complete(moveToTasksMaster(character))
		val banked = stock.bankAndRestockTeleports(movement.moveToNearest(rewarded, MapContentType.BANK))
		return exchange.exchangeAfterTask(banked)
	}

	/**
	 * Walks to a tasks master. This cycle only ever works monster tasks (an
	 * items task is cancelled and redrawn), and the game rejects a task action
	 * at the wrong master with 598 "Tasks Master not found on this map" — so
	 * the master is always resolved by content code, never as "the nearest
	 * tasks master".
	 */
	private suspend fun moveToTasksMaster(character: Character): Character =
		movement.moveToNearest(character, MapContentType.TASKS_MASTER, contentCode = MONSTER_MASTER)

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

		/** The item a task cancel costs. */
		private const val TASKS_COIN = TaskService.TASKS_COIN

		/** Content code of the tasks master for monster tasks (the only master this cycle uses). */
		private const val MONSTER_MASTER = TaskService.MONSTER_MASTER

		/** The game's "Missing required item(s)" status. */
		private const val MISSING_ITEMS = 478

		/** The game's "Monster not found on this map" status: the target despawned. */
		private const val MONSTER_NOT_FOUND = 598

		/** Re-walks per pass after a despawned monster before giving up. */
		private const val MAX_MONSTER_MISSES = 3
	}
}
