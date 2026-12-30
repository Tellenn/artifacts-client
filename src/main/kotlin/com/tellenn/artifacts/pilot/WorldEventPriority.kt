package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.gatheringLevel
import com.tellenn.artifacts.api.model.event.ActiveEvent
import com.tellenn.artifacts.api.model.event.Event
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.npc.NPC
import com.tellenn.artifacts.api.model.npc.NPCType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.engine.ObjectiveKind
import com.tellenn.artifacts.engine.ObjectiveTracker
import com.tellenn.artifacts.engine.PassKind
import com.tellenn.artifacts.engine.PassLane
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.pilot.jobs.DeferredResources
import com.tellenn.artifacts.realtime.ActiveEventState
import com.tellenn.artifacts.services.CombatService
import com.tellenn.artifacts.services.MerchantTradingService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.simulation.BattleEngine
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * The event lane (roadmap #5's priority logic, consumed by #3's loops): a
 * world event outranks the crew's own work.
 *
 * The priority is **Manual → Event → crafter pool → the job's default**:
 * [step] runs before the group-up step and the job pass
 * ([com.tellenn.artifacts.engine.JobEngine]); a manual order source is #12,
 * so today it starts at Event.
 *
 * Matching, per active event (deterministic snapshot order):
 * - **Crafting/gathering event** ([MapContentType.RESOURCE]) — the roster
 *   member whose role gathers that skill goes (mining → miner, woodcutting →
 *   woodworker, alchemy → alchemist), provided their level covers the
 *   resource.
 * - **Fighting event** ([MapContentType.MONSTER]) — the fighter, only when
 *   the battle simulator clears the same ≥[MIN_WIN_RATE]% gate the task
 *   cycle uses.
 * - **Merchant event** ([MapContentType.NPC]) — the crafter goes to the
 *   temporary merchant and sells the bank items it buys that no craft uses
 *   ([MerchantTradingService]).
 *
 * An assigned character abandons its current work: a locked work chunk is
 * **released back to the queue** (unclaimed, progress kept) and the pending
 * interrupt is cleared as the event pass starts. Events that fail to run
 * (unreachable tile, game error) cool down for [RETRY] instead of starving
 * the job loop.
 */
@Service
class WorldEventPriority(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val production: ProductionService,
	private val combat: CombatService,
	private val gear: TaskGearService,
	private val pool: WorkPool,
	private val interrupts: InterruptFlag,
	private val activeEvents: ActiveEventState,
	private val trading: MerchantTradingService,
	/** Resources the world currently defers; an event window reopening its tiles un-defers them. */
	private val deferred: DeferredResources = DeferredResources(),
	private val objectives: ObjectiveTracker? = null,
) : PassLane {

	private val log = LoggerFactory.getLogger(WorldEventPriority::class.java)

	override val kind: PassKind = PassKind.EVENT

	/** Null: the event lane publishes its own EVENT objective while its step runs. */
	override val label: String? = null

	/** The clock, overridable in tests. */
	internal var clock: Clock = Clock.systemUTC()

	/** Event definitions by code, fetched once per process (the catalog is static). */
	private var definitions: Map<String, Event>? = null

	private val resources = ConcurrentHashMap<String, Resource>()
	private val npcs = ConcurrentHashMap<String, NPC>()

	/** Events that failed to run: skipped until their retry instant, so the loop keeps working. */
	private val failedUntil = ConcurrentHashMap<String, Instant>()

	/** What an event asks of a character. */
	internal sealed interface EventTask {
		val event: ActiveEvent
		data class Gather(override val event: ActiveEvent, val resource: Resource) : EventTask
		data class Fight(override val event: ActiveEvent, val monster: Monster) : EventTask
		data class Trade(override val event: ActiveEvent, val npc: NPC) : EventTask
	}

	/** One event-priority step for [name]; true when this pass was spent on an event. */
	override suspend fun step(name: String, objective: PassObjective): Boolean {
		val task = taskFor(name) ?: return false
		interrupts.clear(name) // this pass is the interrupt's destination
		pool.lockedBy(name)?.let { pool.release(it.id) } // an interrupted chunk is unclaimed, not orphaned
		objectives?.publish(name, ObjectiveKind.EVENT, "Événement ${task.event.name}")
		try {
			run(name, task)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (interrupted: PassInterrupted) {
			throw interrupted
		} catch (failure: Exception) {
			failedUntil[key(task.event)] = clock.instant().plus(RETRY)
			log.warn(
				"{} could not answer the \"{}\" event: {} — back to the job for {}.",
				name, task.event.code, failure.message, RETRY,
			)
		} finally {
			objectives?.clear(name, ObjectiveKind.EVENT)
		}
		return true
	}

	/**
	 * The event [name] should serve now, if any: the active event with the
	 * highest content level that matches its role and gates (ties keep the
	 * snapshot order). Travel cost is deliberately ignored — an event is
	 * worth going to; an event with under [MIN_REMAINING] left is dropped.
	 */
	internal suspend fun taskFor(name: String): EventTask? {
		val role = CharacterRoster.byName(name)?.role ?: return null
		val events = activeEvents.snapshot()
		if (events.isEmpty()) return null
		val now = clock.instant()

		var best: EventTask? = null
		var bestLevel = -1
		for (event in events) {
			if (tooLate(event, now)) continue
			if (now.isBefore(failedUntil[key(event)] ?: now)) continue
			val content = definition(event.code)?.content ?: continue

			when (content.type) {
				MapContentType.RESOURCE -> {
					val resource = resource(content.code) ?: continue
					// The event's tiles are live again: any resource the pool
					// deferred (its previous window closed) may be claimed now —
					// one pass that finds no tile re-defers it, so an over-eager
					// reopen is safe.
					deferred.reopen(listOf(resource.code))
					if (roleFor(resource.skill) != role) continue
					if (resource.level <= bestLevel) continue
					val character = gameApi.docs.characters.get(name)
					if (character.gatheringLevel(resource.skill) < resource.level) {
						log.info(
							"{} skips the \"{}\" event: needs {} {} (has {}).",
							name, event.code, resource.skill.name.lowercase(), resource.level,
							character.gatheringLevel(resource.skill),
						)
						continue
					}
					best = EventTask.Gather(event, resource)
					bestLevel = resource.level
				}

				MapContentType.MONSTER -> {
					if (role != CharacterRole.FIGHTER) continue
					val monster = gameApi.docs.monsters.get(content.code)
					if (monster.level <= bestLevel) continue
					val report = BattleEngine.runSimulation(
						gameApi.docs.characters.get(name), monster, iterations = SIM_BATTLES,
					)
					log.info(
						"Event gate: {} vs \"{}\": {}% wins over {} battles (needs >= {}%).",
						name, monster.code, report.winRate, SIM_BATTLES, MIN_WIN_RATE,
					)
					if (report.winRate < MIN_WIN_RATE) continue
					best = EventTask.Fight(event, monster)
					bestLevel = monster.level
				}

				MapContentType.NPC -> {
					if (role != CharacterRole.CRAFTER) continue
					if (best != null) continue
					val merchant = npc(content.code) ?: continue
					if (merchant.type != NPCType.MERCHANT && merchant.type != NPCType.TRADER) continue
					// Nothing to sell means nothing to do: never let the event starve the job.
					if (trading.unusedSellableAt(merchant.code).isEmpty()) continue
					best = EventTask.Trade(event, merchant)
					bestLevel = 0
				}

				else -> continue
			}
		}
		return best
	}

	/**
	 * Runs [task] to the end of one pass: gather and bank at the event tile,
	 * fight the event monster, or sell unused bank items to the temporary
	 * merchant.
	 */
	private suspend fun run(name: String, task: EventTask) {
		val character = gameApi.docs.characters.get(name)
		val tile = task.event.map
		when (task) {
			is EventTask.Gather -> {
				val there = movement.travelTo(character, tile)
				log.info(
					"{} answers the \"{}\" event: gathering \"{}\" at map {} ({},{}).",
					name, task.event.code, task.resource.code, tile.mapId, tile.x, tile.y,
				)
				production.work(there, tile)
			}

			is EventTask.Fight -> {
				val there = movement.travelTo(character, tile)
				val armed = gear.equipFightGear(there, task.monster.code)
				val poised = if (armed.hp < armed.maxHp * WOUNDED_RATIO) combat.recover(armed) else armed
				log.info("{} fights the \"{}\" event monster \"{}\".", name, task.event.code, task.monster.code)
				combat.fight(poised)
			}

			is EventTask.Trade -> {
				log.info(
					"{} answers the \"{}\" event: selling unused items to \"{}\".",
					name, task.event.code, task.npc.code,
				)
				trading.sellUnused(character, task.npc.code, tile)
			}
		}
	}

	/** The event definition by code, from the once-fetched catalog. */
	private suspend fun definition(code: String): Event? {
		val catalog = definitions ?: run {
			val first = gameApi.docs.events.getAll(page = 1, size = 100)
			val rest = (2..first.pages).flatMap { gameApi.docs.events.getAll(page = it, size = 100).data }
			(first.data + rest).associateBy { it.code }.also { definitions = it }
		}
		return catalog[code]
	}

	/** One resource by code, cached; unknown codes skip the event. */
	private suspend fun resource(code: String): Resource? {
		resources[code]?.let { return it }
		val fetched = try {
			gameApi.docs.resources.get(code)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (unknown: Exception) {
			log.info("Event resource \"{}\" is not in the catalog: {}.", code, unknown.message)
			return null
		}
		resources[code] = fetched
		return fetched
	}

	/** One NPC by code, cached; unknown codes skip the event. */
	private suspend fun npc(code: String): NPC? {
		npcs[code]?.let { return it }
		val fetched = try {
			gameApi.docs.npcs.get(code)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (unknown: Exception) {
			log.info("Event NPC \"{}\" is not in the catalog: {}.", code, unknown.message)
			return null
		}
		npcs[code] = fetched
		return fetched
	}

	/** The roster role that gathers [skill]; null for skills nobody on the crew gathers. */
	private fun roleFor(skill: GatheringSkill): CharacterRole? = when (skill) {
		GatheringSkill.MINING -> CharacterRole.MINER
		GatheringSkill.WOODCUTTING -> CharacterRole.WOODWORKER
		GatheringSkill.ALCHEMY -> CharacterRole.ALCHEMIST_COOK
		GatheringSkill.FISHING -> null
	}

	private fun tooLate(event: ActiveEvent, now: Instant): Boolean =
		runCatching { Instant.parse(event.expiration).isBefore(now.plus(MIN_REMAINING)) }.getOrDefault(false)

	private fun key(event: ActiveEvent): String =
		"${event.code}:${event.map.mapId}:${event.map.x}:${event.map.y}"

	companion object {
		/** Battles the fight-event gate runs; the local engine is cheap and needs no API calls. */
		private const val SIM_BATTLES = 30

		/** Minimum simulated win rate (percent) before a fighting event is attempted. */
		private const val MIN_WIN_RATE = 90.0

		/** How long a failed event is skipped before retrying. */
		private val RETRY: Duration = Duration.ofMinutes(10)

		/** An event with less than this left is dropped: no time to reach and work it. */
		private val MIN_REMAINING: Duration = Duration.ofMinutes(1)

		/** Fight only above this fraction of max HP (the task cycle's rest threshold). */
		private const val WOUNDED_RATIO = 0.55
	}
}
