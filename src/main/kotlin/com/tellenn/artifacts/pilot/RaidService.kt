package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.api.model.action.EquipRequest
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.raid.Raid
import com.tellenn.artifacts.api.model.shared.ItemSlot
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.crew.groupFightRoleOf
import com.tellenn.artifacts.engine.ObjectiveKind
import com.tellenn.artifacts.engine.ObjectiveTracker
import com.tellenn.artifacts.engine.PassKind
import com.tellenn.artifacts.engine.PassLane
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CombatService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.simulation.BattleEngine
import com.tellenn.artifacts.simulation.EquippedPotion
import com.tellenn.artifacts.simulation.PotionResolver
import com.tellenn.artifacts.simulation.TeamPotions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Raids (roadmap #9): the weekly cooperative boss encounters, run by the
 * fixed trio (fighter leader + crafter + woodworker) while everyone else
 * keeps working.
 *
 * One scheduler coroutine watches the [Raid] catalog: for each opening it
 * wakes [GATE_LEAD] before the start, simulates the trio against the raid's
 * boss (potions from the bank included when they make the difference), and
 * only arms the run when **every** battle ends with the whole team alive
 * ([FULL_SURVIVAL]) — a death sends a character back to spawn, so survival
 * outranks damage. Among raids due at the same time, the highest-level boss
 * that passes the gate wins; a raid already started is ignored.
 *
 * An armed run ([RaidEncounter]) is then driven by the participants' own
 * passes ([step], called from [com.tellenn.artifacts.engine.JobEngine]):
 * travel to the raid map, equip combat gear, heal to full, then fight →
 * rest → fight while the raid lasts.
 */
class RaidService(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val gear: TaskGearService,
	private val combat: CombatService,
	private val bank: BankService,
	private val equipment: EquipmentService,
	private val interrupts: InterruptFlag,
	private val objectives: ObjectiveTracker? = null,
) : AutoCloseable, PassLane {

	private val log = LoggerFactory.getLogger(RaidService::class.java)

	override val kind: PassKind = PassKind.RAID

	/** Null: the raid lane publishes its own RAID objective while its step runs. */
	override val label: String? = null

	/** The clock, overridable in tests. */
	internal var clock: Clock = Clock.systemUTC()

	/** Waiting seam, overridable in tests (virtual time by default under `runTest`). */
	internal var sleep: suspend (Duration) -> Unit = { delay(it.toMillis()) }

	private val scope = CoroutineScope(
		SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, throwable ->
			log.error("Raid scheduler failed: {}", throwable.message, throwable)
		},
	)

	private var scheduler: Job? = null

	/** The run the trio is on right now, if any. */
	@Volatile
	private var raidEncounter: RaidEncounter? = null

	/**
	 * The armed run, read-only for observers (the report API, roadmap #9):
	 * null when the trio is on its normal jobs. The encounter's own fields
	 * are the thread-safe coordination state, safe to read from any thread.
	 */
	val encounter: RaidEncounter? get() = raidEncounter

	/** Starts the raid scheduler once (best-effort: it retries on its own). */
	@Synchronized
	fun start() {
		if (scheduler?.isActive == true) return
		scheduler = scope.launch(CoroutineName("raid-scheduler")) { scheduleForever() }
		log.info("Raid scheduler started.")
	}

	override fun close() = scope.cancel(CancellationException("Raid scheduler stopped"))

	/**
	 * The scheduler loop: read the catalog, sleep to the next opening's gate,
	 * then pick and run the best raid that passes the survival gate.
	 */
	internal suspend fun scheduleForever() {
		while (currentCoroutineContext().isActive) {
			val catalog = try {
				gameApi.docs.raids.getAll(size = 100).data
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				log.warn("Raid catalog unavailable: {} — retrying in 10 minutes.", failure.message)
				sleep(RETRY)
				continue
			}

			val now = clock.instant()
			val next = catalog
				.mapNotNull { raid -> gateInstant(raid, now)?.let { it to raid } }
				.minByOrNull { it.first }
			if (next == null) {
				sleep(IDLE)
				continue
			}
			val wait = Duration.between(now, next.first)
			if (!wait.isNegative) sleep(wait)
			handleDueRaids(catalog)
		}
	}

	/**
	 * The gate instant for [raid]: [GATE_LEAD] before its opening; [now]
	 * itself when the gate window is already open; null once the raid started
	 * (the catalog will then show the next opening).
	 */
	internal fun gateInstant(raid: Raid, now: Instant): Instant? {
		val next = parseInstant(raid.nextStartAt) ?: return null
		val gate = next.minus(GATE_LEAD)
		return when {
			now.isBefore(gate) -> gate
			now.isBefore(next) -> now
			else -> null
		}
	}

	/** Gate and maybe run the raids opening within [GATE_WINDOW], highest-level boss first. */
	private suspend fun handleDueRaids(catalog: List<Raid>) {
		val now = clock.instant()
		val due = catalog.filter { raid ->
			val next = parseInstant(raid.nextStartAt) ?: return@filter false
			!next.isBefore(now) && next.isBefore(now.plus(GATE_WINDOW))
		}
		if (due.isEmpty()) return

		val bosses = due.mapNotNull { raid ->
			try {
				raid to gameApi.docs.monsters.get(raid.monster)
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				log.warn("Raid \"{}\": boss \"{}\" unavailable: {}.", raid.code, raid.monster, failure.message)
				null
			}
		}.sortedByDescending { (_, boss) -> boss.level }
		if (bosses.isEmpty()) return

		val team = participants()
		for ((raid, boss) in bosses) {
			val potions = raidPotions(raid, boss, team) ?: continue
			runEncounter(raid, boss, team, potions)
			break
		}
		// Never re-arm on the same opening, whatever the outcome.
		sleep(GATE_WINDOW.plusMinutes(1))
	}

	/** The trio the raid runs with: fighter (leader), crafter, woodworker. */
	internal suspend fun participants(): List<Character> = listOf(
		CharacterRole.FIGHTER,
		CharacterRole.CRAFTER,
		CharacterRole.WOODWORKER,
	).map { role ->
		val member = CharacterRoster.byRole(role) ?: error("the roster has no $role")
		gameApi.docs.characters.get(member.name)
	}

	/**
	 * The raid gate: the trio must survive EVERY simulated battle, not just
	 * win most. Potions from the bank are resolved on the same survival
	 * metric: an empty plan means the team is already safe without them, null
	 * means even with potions somebody could die (skip the raid).
	 */
	internal suspend fun raidPotions(raid: Raid, boss: Monster, team: List<Character>): TeamPotions? {
		val baseline = BattleEngine.runTeamSimulation(team, boss, iterations = GATE_BATTLES)
		log.info(
			"Raid gate: {} vs \"{}\" ({}): {}% survival over {} battles (needs 100%).",
			team.map { it.name }, boss.code, raid.code, baseline.survivalRate, GATE_BATTLES,
		)
		if (baseline.survivalRate >= FULL_SURVIVAL) return emptyMap()

		val stock = bank.contents()
		if (stock.isEmpty()) {
			log.warn("Raid \"{}\": no bank potions to close the survival gap — skipping.", raid.code)
			return null
		}
		val resolution = PotionResolver.resolve(
			team = team,
			monster = boss,
			bank = stock,
			catalog = bankPotions(stock),
			iterations = GATE_BATTLES,
			minRate = FULL_SURVIVAL,
			metric = { it.survivalRate },
		)
		if (resolution == null) {
			log.warn("Raid \"{}\": even with bank potions survival is not guaranteed — skipping.", raid.code)
			return null
		}
		log.info(
			"Raid potions resolved: {}% survival with {}.",
			resolution.rate,
			resolution.potions.mapValues { (_, potions) -> potions.map { it.code } },
		)
		return resolution.potions
	}

	/** The utility catalog for the bank's stocked codes (potions are `utility` items). */
	private suspend fun bankPotions(stock: Map<String, Int>): Map<String, Item> {
		val catalog = mutableMapOf<String, Item>()
		var page = 1
		while (true) {
			val result = gameApi.docs.items.getAll(type = "utility", page = page, size = 100)
			result.data.filter { it.code in stock }.forEach { catalog[it.code] = it }
			if (page >= result.pages) return catalog
			page += 1
		}
	}

	/**
	 * Arm a run: resolve the raid map and publish the encounter, flagging the
	 * trio. Returns null when no raid map is reachable. Exposed for tests.
	 */
	internal suspend fun arm(
		raid: Raid,
		boss: Monster,
		team: List<Character>,
		potions: TeamPotions = emptyMap(),
	): RaidEncounter? {
		val target: GameMap = try {
			movement.nearestTile(team.first(), MapContentType.RAID, raid.code)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (failure: Exception) {
			log.warn("No reachable raid map for \"{}\": {} — skipping.", raid.code, failure.message)
			return null
		}
		val plan = RaidEncounter(
			raid = raid,
			boss = boss,
			target = target,
			leader = team.first().name,
			participants = team.map { it.name },
			armedAt = clock.instant(),
			potions = potions,
		)
		raidEncounter = plan
		team.forEach { interrupts.request(it.name, INTERRUPT_REASON) }
		log.info(
			"Raid \"{}\" ({}): {} heading to map {} ({},{}).",
			raid.code, boss.code, plan.participants, target.mapId, target.x, target.y,
		)
		return plan
	}

	/** Arm and drive one raid until it ends (window over, boss dead, or a character fell). */
	private suspend fun runEncounter(
		raid: Raid,
		boss: Monster,
		team: List<Character>,
		potions: TeamPotions,
	) {
		val plan = arm(raid, boss, team, potions) ?: return
		val starts = parseInstant(raid.nextStartAt) ?: clock.instant()
		val ends = starts.plus(Duration.ofHours(raid.schedule.durationHours.toLong()))
		try {
			while (!plan.done.isCompleted && clock.instant().isBefore(ends) &&
				currentCoroutineContext().isActive
			) {
				sleep(POLL)
			}
		} finally {
			plan.finish()
			raidEncounter = null
			log.info("Raid \"{}\" run over after {} fight(s).", raid.code, plan.fights)
		}
	}

	/**
	 * One raid step for [name]; true when a raid run concerns it (and the job
	 * pass must not run). The participants drive the [RaidEncounter] state
	 * machine: prepare → fight (leader) → rest (everyone) → fight …
	 */
	override suspend fun step(name: String, objective: PassObjective): Boolean {
		val plan = encounter ?: return false
		if (name !in plan.participants || plan.phase == RaidPhase.DONE) return false
		interrupts.clear(name) // this pass is the interrupt's destination
		objectives?.publish(name, ObjectiveKind.RAID, "Raid ${plan.raid.name} (${plan.phase.name})")
		try {
			when (plan.phase) {
				RaidPhase.PREPARING -> prepare(plan, name)
				RaidPhase.FIGHTING -> fight(plan, name)
				RaidPhase.RESTING -> rest(plan, name)
				RaidPhase.DONE -> return false
			}
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (interrupted: PassInterrupted) {
			throw interrupted
		} catch (failure: Exception) {
			log.warn(
				"{}: raid \"{}\" step failed: {} — ending the raid run.",
				name, plan.raid.code, failure.message,
			)
			plan.finish()
		} finally {
			objectives?.clear(name, ObjectiveKind.RAID)
		}
		return true
	}

	/** Travel, gear and heal; the last one in flips the run to fighting. */
	private suspend fun prepare(plan: RaidEncounter, name: String) {
		if (clock.instant().isAfter(plan.armedAt.plus(PREP_TIMEOUT))) {
			log.warn("Raid \"{}\" preparation timed out.", plan.raid.code)
			plan.finish()
			return
		}
		if (name in plan.ready) {
			pause()
			return
		}

		val character = gameApi.docs.characters.get(name)
		val there = movement.travelTo(character, plan.target)
		if (!onTile(there, plan.target)) {
			log.info("{} has not reached the raid map yet.", name)
			pause()
			return
		}
		// Equipping trips to the bank: come back to the raid map afterwards.
		// The group-fight doctrine dresses the trio by role: the leader (the
		// fighter) tanks, the two helpers strike.
		val geared = gear.equipGroupFightGear(there, plan.boss.code, groupFightRoleOf(name))
		val stocked = equipRaidPotions(geared, plan.potions[name].orEmpty())
		val back = movement.travelTo(stocked, plan.target)
		if (!onTile(back, plan.target)) {
			pause()
			return
		}
		val healed = if (back.hp < back.maxHp) combat.recover(back) else back
		plan.ready += name
		log.info(
			"{} is ready for raid \"{}\" ({}/{} at {}/{} HP).",
			name, plan.raid.code, plan.ready.size, plan.participants.size, healed.hp, healed.maxHp,
		)
		startWhenReady(plan)
		if (plan.phase == RaidPhase.PREPARING) pause()
	}

	/**
	 * Bring the gate's potion plan for [character]: one bank trip, withdraw the
	 * planned stacks and equip them into the utility slots (the game caps a
	 * utility at [PotionResolver.MAX_UTILITY_QUANTITY]). The plan's quantities
	 * are what the gate simulated, so the gate stays honest.
	 */
	internal suspend fun equipRaidPotions(
		character: Character,
		potions: List<EquippedPotion>,
	): Character {
		val slots = potions.take(PotionResolver.UTILITY_SLOTS)
		if (slots.isEmpty()) return character
		var current = movement.moveToNearest(character, MapContentType.BANK)
		current = bank.withdraw(current, slots.map { SimpleItem(it.code, it.quantity) })
		current = equipment.equip(
			current,
			slots.mapIndexed { index, potion ->
				EquipRequest(
					code = potion.code,
					slot = if (index == 0) ItemSlot.UTILITY1 else ItemSlot.UTILITY2,
					quantity = potion.quantity,
				)
			},
		)
		return bank.depositAll(current)
	}

	private fun startWhenReady(plan: RaidEncounter) {
		synchronized(plan) {
			if (plan.phase != RaidPhase.PREPARING) return
			if (!plan.ready.containsAll(plan.participants)) return
			plan.rested.addAll(plan.participants) // everyone is rested after prep
			plan.phase = RaidPhase.FIGHTING
			log.info("Raid \"{}\": the trio is in place, fighting starts.", plan.raid.code)
		}
	}

	/** The leader fights once the whole trio is rested; the fight sends everyone to rest. */
	private suspend fun fight(plan: RaidEncounter, name: String) {
		if (name != plan.leader || !plan.rested.containsAll(plan.participants)) {
			pause()
			return
		}
		val participants = plan.participants - name
		val result = combat.fightTeam(name, participants, mode = "raid")
		plan.fights += 1
		val fallen = result.characters.filter { it.hp <= 0 }
		log.info(
			"{} led raid fight #{} on \"{}\": {} in {} turns{}.",
			name, plan.fights, plan.boss.code, result.fight.result, result.fight.turns,
			if (fallen.isEmpty()) "" else ", fallen: ${fallen.map { it.name }}",
		)
		if (fallen.isNotEmpty()) {
			log.warn(
				"Raid \"{}\": {} reached 0 HP and is back at spawn — ending the raid run.",
				plan.raid.code, fallen.map { it.name },
			)
			plan.finish()
			return
		}
		plan.rested.clear()
		plan.phase = RaidPhase.RESTING
	}

	/** Rest after a raid fight; the last one rested reopens fighting. */
	private suspend fun rest(plan: RaidEncounter, name: String) {
		if (name !in plan.rested) {
			val character = gameApi.docs.characters.get(name)
			if (character.hp < character.maxHp) {
				combat.recover(character)
				log.info("{} recovered after the raid fight.", name)
			}
			plan.rested += name
		}
		synchronized(plan) {
			if (plan.phase == RaidPhase.RESTING && plan.rested.containsAll(plan.participants)) {
				plan.phase = RaidPhase.FIGHTING
			}
		}
		if (plan.phase == RaidPhase.RESTING) pause()
	}

	private fun onTile(character: Character, tile: GameMap): Boolean =
		character.mapId == tile.mapId && character.x == tile.x && character.y == tile.y

	/** Yield while another participant's action is in flight (never a busy spin). */
	private suspend fun pause() = sleep(WAIT)

	private fun parseInstant(text: String): Instant? = runCatching { Instant.parse(text) }.getOrNull()

	companion object {
		/** How long before an opening the survival gate runs. */
		internal val GATE_LEAD: Duration = Duration.ofMinutes(5)

		/** Raids opening within this window are gated together (highest boss level first). */
		private val GATE_WINDOW: Duration = Duration.ofMinutes(6)

		/** Battles the raid gate runs; the local engine is cheap and needs no API calls. */
		internal const val GATE_BATTLES = 30

		/** 100% or nothing: one simulated death skips the raid. */
		private const val FULL_SURVIVAL = 100.0

		/** The interrupt reason a raid run carries. */
		private val INTERRUPT_REASON = InterruptReason.RAID

		/** Catalog retry after a failed read. */
		private val RETRY: Duration = Duration.ofMinutes(10)

		/** Catalog idle wait when no opening is known. */
		private val IDLE: Duration = Duration.ofHours(1)

		/** How often the armed run re-checks its window. */
		private val POLL: Duration = Duration.ofMinutes(1)

		/** How long the trio may take to gather on the raid map before the run is abandoned. */
		private val PREP_TIMEOUT: Duration = Duration.ofMinutes(30)

		/** Yield between waiting steps. */
		private val WAIT: Duration = Duration.ofSeconds(2)
	}
}
