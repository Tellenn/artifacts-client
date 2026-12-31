package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.command.ManualCommand
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MaterialCrafter
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.RoamingCombatService
import com.tellenn.artifacts.services.TaskGearService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The manual orders that send a crew member out into the world (audit
 * Phase 2b): gather, fight, group-up, grind and craft — everything the
 * runner does with its own trades, as opposed to the town errands
 * ([ManualMarketOrders]) and the grand exchange ([ManualExchangeOrders]).
 *
 * Each method executes one [ManualCommand] against the fetched character
 * and returns the report's summary (or, for a craft, its wait on the
 * crew's materials); the lane ([ManualTaskService]) owns queueing, routing
 * and reports.
 */
@Service
class ManualFieldOrders(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val production: ProductionService,
	/** The one material-acquisition ladder a craft order runs (bank first, then the crew's pool). */
	private val materialCrafter: MaterialCrafter,
	private val taskGear: TaskGearService,
	private val roaming: RoamingCombatService,
	private val groupUp: GroupUpService,
	private val costs: MaterialCostEstimator,
	private val pool: WorkPool,
) {

	private val log = LoggerFactory.getLogger(ManualFieldOrders::class.java)

	/**
	 * Craft the ordered item through the one acquisition ladder: banked
	 * materials craft now; a producible shortfall is delegated to the shared
	 * pool and the order waits for it (returning to the lane's back so the job
	 * keeps running meanwhile). Only a craft that can never proceed fails.
	 */
	suspend fun craft(character: Character, command: ManualCommand): ManualRunOutcome {
		val code = checkNotNull(command.code)
		val quantity = command.quantity ?: 1
		val before = bank.contents()[code] ?: 0
		if (before >= quantity) return ManualRunOutcome("already in bank: $before ×\"$code\"")
		val crafted = materialCrafter.craft(character, code, quantity)
		if (crafted != null) {
			val gained = (bank.contents()[code] ?: 0) - before
			return ManualRunOutcome("crafted $gained ×\"$code\"")
		}
		val queued = pool.queue()
			.filter { it.requester == character.name && it.goal == code }
			.map { it.itemCode }
			.distinct()
		check(queued.isNotEmpty()) { "cannot acquire the materials for \"$code\" this pass" }
		return ManualRunOutcome("waiting for materials: ${queued.joinToString()}", waiting = true)
	}

	/** Gather the ordered item at its resource (one full bag when no quantity), then bank. */
	suspend fun gather(character: Character, command: ManualCommand): String {
		val code = checkNotNull(command.code)
		val resource = checkNotNull(costs.resourceDropping(code)) { "no resource gathers \"$code\"" }
		var current = taskGear.equipWisdomGear(character)
		val tile = movement.nearestTile(current, contentCode = resource.code)
		val before = bank.contents()[code] ?: 0
		current = if (command.quantity == null) {
			production.work(current, tile)
		} else {
			val gathered = production.gather(current, tile, code, command.quantity)
			bank.depositAll(movement.moveToNearestAvailableBank(gathered))
		}
		val gained = (bank.contents()[code] ?: 0) - before
		log.info("{}: manual gather done: {} ×\"{}\" at \"{}\".", current.name, gained, code, resource.code)
		return "gathered $gained ×\"$code\" at \"${resource.code}\""
	}

	/** One fight: a normal/elite monster solo, a boss as a group-up call, raid bosses refused. */
	suspend fun fight(character: Character, command: ManualCommand): String {
		val monster = gameApi.docs.monsters.get(checkNotNull(command.monster))
		return when (monster.type) {
			MonsterType.BOSS -> postGroupUp(character, monster)

			MonsterType.NORMAL, MonsterType.ELITE -> {
				roaming.fightOnce(character, monster.code)
				"fought \"${monster.code}\" once"
			}

			MonsterType.RAID_BOSS ->
				error("\"${monster.code}\" is a raid boss — raid content belongs to the raid lane (#9)")
		}
	}

	/** Assemble the crew on one boss: the explicit group-up order, no fight order involved. */
	suspend fun assemble(character: Character, command: ManualCommand): String =
		postGroupUp(character, gameApi.docs.monsters.get(checkNotNull(command.monster)))

	/** Post a group-up call for [boss] through the team gate and report it. */
	private suspend fun postGroupUp(character: Character, boss: Monster): String {
		check(boss.type == MonsterType.BOSS) {
			"\"${boss.code}\" is not a boss (type ${boss.type.name.lowercase()}) — group-up is boss content"
		}
		check(groupUp.requestBoss(boss.code, character)) {
			"no group-up posted for \"${boss.code}\": a call is already live, no boss tile is " +
				"reachable, or the team simulation is below its win gate"
		}
		return "group-up call posted for boss \"${boss.code}\""
	}

	/** Grind a named drop from one specific monster until the quantity is banked. */
	suspend fun grind(character: Character, command: ManualCommand): String {
		val code = checkNotNull(command.code)
		val monster = checkNotNull(command.monster)
		val before = bank.contents()[code] ?: 0
		roaming.grindMonster(character, monster, code, checkNotNull(command.quantity))
		val gained = (bank.contents()[code] ?: 0) - before
		return "grinded $gained ×\"$code\" from \"$monster\""
	}
}
