package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CraftProgressionService
import com.tellenn.artifacts.services.HuntFallback
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.PendingItemsService
import com.tellenn.artifacts.services.TaskGearService
import kotlinx.coroutines.delay
import org.springframework.stereotype.Service
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The job of the [CharacterRole.CRAFTER] (Renoir, skin `necromancer`).
 *
 * Every pass starts with housekeeping: the bag and gold go to the bank, then
 * every pending delivery (raid rewards, roadmap #9) is claimed and banked.
 * Then the progression cycle: level weapon/gear/jewelry crafting as fast as
 * possible — first the crew's current-tier gear, then the cheapest-in-time
 * grind recipe — all orchestrated in [CraftProgressionService]. Wears the
 * bank's best wisdom gear (crafting XP scales with wisdom).
 *
 * When the pass crafted nothing, the fallbacks run in order: a boss group-up
 * for a need no craft can supply, then a combat chunk of the pool
 * ([CombatChunkWork] — the crafter's pool specialty), then any gathering
 * chunk it can serve ([ResourceProduction.servePool]). When the pool still
 * holds the crafter's material needs the crew is already on them: the pass
 * waits for the bank ([WAIT_INTERVAL], bounded per pending set) instead of
 * leaving the crafting cycle for a whole task pass. Only with nothing pending
 * does it hunt a task to level up.
 */
@Service
class CrafterJob(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val pending: PendingItemsService,
	private val taskGear: TaskGearService,
	private val progression: CraftProgressionService,
	private val groupUp: GroupUpService,
	private val combatChunks: CombatChunkWork,
	private val gatherChunks: ResourceProduction,
	private val hunt: HuntFallback,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.CRAFTER

	override val passLabel: String = "Je fabrique"

	/** Sleeps between two passes while the crew works on the crafter's materials; overridable in tests. */
	internal var wait: suspend (Duration) -> Unit = { delay(it.inWholeMilliseconds) }

	/** The pending set the wait budget below counts against; a changed set gets a fresh budget. */
	private var lastPending: Set<String> = emptySet()

	/** Waits already spent on [lastPending]. */
	private var waitedPasses: Int = 0

	override suspend fun pass(name: String, objective: PassObjective) {
		var crafter = gameApi.docs.characters.get(name)
		crafter = cleanInventory(crafter)
		crafter = collectPending(crafter)
		crafter = taskGear.equipWisdomGear(crafter)
		val crew = gameApi.docs.account.myCharacters()
		objective.say("Je prépare le prochain artisanat")
		val outcome = progression.work(crafter, crew)
		if (outcome.worked) return

		// Nothing crafted: a need no craft can supply is a boss hunt, then the
		// pool's work (combat first, the crafter's specialty, then any chunk it
		// can gather), then waiting for the crew's materials, then a task.
		outcome.bossOnlyNeeds.firstOrNull()?.let { objective.say("Je cherche un boss pour $it") }
		val bossRequested = outcome.bossOnlyNeeds.any { groupUp.requestBossFor(it, outcome.character) }
		if (bossRequested) return
		if (combatChunks.serve(outcome.character, objective) == CombatChunkWork.Outcome.WORKED) return
		if (gatherChunks.servePool(outcome.character, objective)) return
		if (awaitCrewMaterials(name, outcome.pendingMaterials, objective)) return
		log.info("{} has nothing to craft and nothing pending in the pool — hunting a task to level up.", name)
		objective.say("Je fais une tâche pour m'entraîner")
		hunt.work(outcome.character)
	}

	/**
	 * The pool still holds this crafter's material needs: the crew is on them,
	 * so wait for the bank instead of wandering into a whole task pass (a hunt
	 * runs for hours, far past the next delivery). The wait is bounded per
	 * pending set ([MAX_WAIT_PASSES]): when the crew made no progress, the
	 * crafter trains rather than idling forever. Returns whether it waited.
	 */
	private suspend fun awaitCrewMaterials(name: String, pendingMaterials: Set<String>, objective: PassObjective): Boolean {
		if (pendingMaterials.isEmpty()) return false
		if (pendingMaterials != lastPending) {
			lastPending = pendingMaterials
			waitedPasses = 0
		}
		if (waitedPasses >= MAX_WAIT_PASSES) return false
		waitedPasses++
		log.info(
			"{}: the crew still owes {} (pass {}/{}) — waiting for the bank.",
			name, pendingMaterials, waitedPasses, MAX_WAIT_PASSES,
		)
		objective.say("J'attends les matériaux de l'équipe")
		wait(WAIT_INTERVAL)
		return true
	}

	/** Start the pass empty-handed: the whole bag and gold at the bank. */
	private suspend fun cleanInventory(crafter: Character): Character =
		bank.depositAll(movement.moveToNearest(crafter, MapContentType.BANK))

	/** Fetch every pending delivery and store it in the bank (raid rewards land there). */
	private suspend fun collectPending(crafter: Character): Character {
		val deliveries = pending.pending()
		if (deliveries.isEmpty()) return crafter
		var current = crafter
		for (delivery in deliveries) {
			current = pending.claim(current, delivery.id)
			log.info("{} claimed pending {} ({}).", current.name, delivery.id, delivery.description)
		}
		return bank.depositAll(current)
	}

	companion object {
		private val log = org.slf4j.LoggerFactory.getLogger(CrafterJob::class.java)

		/** Pause between two passes while waiting for delegated materials. */
		internal val WAIT_INTERVAL: Duration = 30.seconds

		/**
		 * Waits per pending set: ten minutes of patience before the crafter stops
		 * waiting and trains instead. A set that changes (a material served or
		 * newly needed) starts a fresh budget.
		 */
		internal const val MAX_WAIT_PASSES = 20
	}
}
