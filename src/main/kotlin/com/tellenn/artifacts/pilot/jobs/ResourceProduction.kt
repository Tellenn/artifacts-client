package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.craftLevel
import com.tellenn.artifacts.api.model.character.gatheringLevel
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.engine.WorkChunk
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.pilot.affinity
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.BankStockShortfall
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.CraftingBenchmark
import com.tellenn.artifacts.services.HuntFallback
import com.tellenn.artifacts.services.InventoryFill
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.TaskGearService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The starter activity a gatherer role runs, in priority order (roadmap #3):
 *
 *  1. **help the crew** — work a chunk of the shared material pool if one is
 *     live (#4) *and* the character's skill level covers the chunk's
 *     resource: the pool is free, so any gatherer able to serve a chunk may
 *     take it, and a chunk it cannot gather stays OPEN for its expiry
 *     instead of being locked. Its role's own trade comes first
 *     ([CharacterRole.affinity]) — a miner takes ore before wood, but never
 *     refuses the wood when no ore is open. A chunk is claimed/locked on
 *     start and completed by banking its quantity, lock and progress
 *     observable;
 *  2. **hunt when too far behind** — if the character's job skill is
 *     [HUNT_GAP] levels under the crafter's lowest crafting level
 *     ([CraftingBenchmark]), gathered material is unusable: run one task pass
 *     ([HuntFallback]) to level up instead;
 *  3. **level the job** — otherwise the default [Spec]: dress for the task
 *     (the bank's best wisdom gear), find the nearest tile hosting the
 *     resource, then one [ProductionService] pass — gather until the bag is
 *     full, craft the product if any (auto-sized to the bag), bank everything.
 *
 * High-level by construction: it only touches the fetch API for fresh
 * character data and the low-level services.
 */
@Service
class ResourceProduction(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val production: ProductionService,
	private val craft: CraftService,
	private val taskGear: TaskGearService,
	private val costs: MaterialCostEstimator,
	private val bus: InterCharacterBus,
	private val bank: BankService,
	private val benchmark: CraftingBenchmark,
	private val hunt: HuntFallback,
) {

	private val log = LoggerFactory.getLogger(ResourceProduction::class.java)

	/** What a [ResourceProduction] pass works on. */
	data class Spec(
		/** The tile content code of the resource, e.g. "copper_rocks". */
		val resource: String,
		/** The gathering skill of the resource — the level the hunt rule compares. */
		val skill: GatheringSkill,
		/**
		 * The item to craft from what gathering yields, if any — the craft
		 * quantity auto-sizes to the bag. Null = gather and bank only.
		 */
		val product: String? = null,
	)

	/** One pass for the character [name] on [spec], a work chunk, or a hunt; ends banked either way. */
	suspend fun pass(name: String, spec: Spec, objective: PassObjective = PassObjective.NONE) {
		var current = gameApi.docs.characters.get(name)
		current = taskGear.equipWisdomGear(current)
		if (serveChunk(current, spec, objective)) return
		if (shouldHunt(current, spec)) {
			objective.say("Je fais une tâche pour rattraper mon niveau")
			hunt.work(current)
			return
		}
		val refined = try {
			refineFromBank(current, spec, objective)
		} catch (shortfall: BankStockShortfall) {
			// The bank changed between the stock read and the withdrawal (the
			// crafter withdraws from the same bank): gather this pass instead of
			// failing into the 10-minute retry. The bank trip moved the
			// character, so refresh its snapshot before planning the gather.
			log.info("{}: {} — gathering instead.", name, shortfall.message)
			current = gameApi.docs.characters.get(name)
			false
		}
		if (refined) return
		objective.say(
			when (spec.product) {
				null -> "Je récolte ${spec.resource}"
				else -> "Je récolte ${spec.resource} pour fabriquer ${spec.product}"
			},
		)
		val tile = movement.nearestTile(current, contentCode = spec.resource)
		production.work(current, tile, spec.product?.let { ProductionService.CraftSpec(it) })
	}

	/**
	 * Bank-first refinement: when the bank already holds the materials of
	 * [Spec.product], turn them into the product instead of gathering more raw
	 * stock. One bounded batch per pass ([REFINE_BATCH]) so the bag never
	 * overflows; the next pass refines the rest. Returns whether the pass was
	 * spent refining.
	 */
	private suspend fun refineFromBank(character: Character, spec: Spec, objective: PassObjective): Boolean {
		val product = spec.product ?: return false
		val stock = bank.contents()
		if (stock.isEmpty()) return false
		val recipe = runCatching { craft.recipe(product) }.getOrNull() ?: return false
		val skill = recipe.skill ?: return false
		if (recipe.items.isEmpty()) return false
		if (character.craftLevel(skill) < (recipe.level ?: 0)) return false
		val covered = recipe.items.minOfOrNull { (stock[it.code] ?: 0) / it.quantity } ?: 0
		if (covered <= 0) return false
		// One batch must fit the bag in item units: the materials are withdrawn
		// at once, and the products replace them.
		val perProduct = recipe.items.sumOf { it.quantity }
		val byBag = InventoryFill.freeSlots(character) / perProduct
		if (byBag <= 0) return false
		val quantity = minOf(covered, REFINE_BATCH, byBag)
		log.info("{} refines {} ×\"{}\" from the bank before gathering.", character.name, quantity, product)
		objective.say("Je fabrique $product depuis la banque")
		production.craftFromBank(character, product, quantity)
		return true
	}

	/**
	 * The hunt rule: [HUNT_GAP] or more levels under the crafter's lowest
	 * crafting level means the character cannot supply anything the crew can
	 * use yet, so levelling the job is replaced by a task pass.
	 */
	private suspend fun shouldHunt(character: Character, spec: Spec): Boolean {
		val level = character.gatheringLevel(spec.skill)
		val benchmarkLevel = benchmark.lowestCraftingLevel()
		val gap = benchmarkLevel - level
		if (gap < HUNT_GAP) return false
		log.info(
			"{} is {} level(s) behind the crafter ({} {} vs {}) — hunting tasks to catch up.",
			character.name, gap, spec.skill.name.lowercase(), level, benchmarkLevel,
		)
		return true
	}

	/**
	 * Serve one chunk of the shared pool for [character] with no default spec
	 * of its own: the chunk's own resource is the work. The crafter's fallback
	 * runs it after its combat lane, so any role helps with the pool's
	 * gathering through the same code path as a gatherer's pass.
	 */
	suspend fun servePool(character: Character, objective: PassObjective = PassObjective.NONE): Boolean =
		serveChunk(character, fallback = null, objective)

	/**
	 * Work a pool chunk — the one already locked by this character (a chunk
	 * spans several bag-passes, the lock persists across passes), or the next
	 * OPEN one it can actually gather ([claimable]). [fallback] is the pass's
	 * own spec when it has one: a chunk asking for its product is served by
	 * it.
	 *
	 * No claim-time bank check: the open work already mirrors the
	 * requester's *current* shortfall (reconciled from the bank at queue
	 * time, #4), and the crafter no longer self-gathers what it delegates
	 * — so a covered chunk cannot be claimed in the first place, and a
	 * chunk's supply is bounded by its own quantity.
	 */
	private suspend fun serveChunk(character: Character, fallback: Spec?, objective: PassObjective): Boolean {
		val chunk = bus.lockedBy(character.name) ?: claimable(character, fallback?.product) ?: return false

		val spec = when {
			fallback != null && chunk.itemCode == fallback.product -> fallback
			else -> costs.resourceDropping(chunk.itemCode)?.let { Spec(resource = it.code, skill = it.skill) }
				?: run {
					log.info(
						"{} drops the chunk of {} ×\"{}\" — not a gatherable drop.",
						character.name, chunk.quantity, chunk.itemCode,
					)
					bus.drop(chunk.id)
					return false
				}
		}

		log.info(
			"{} works {}'s chunk: {}/{} ×\"{}\" banked — this pass banks one bag.",
			character.name, chunk.requester, chunk.banked, chunk.quantity, chunk.itemCode,
		)
		objective.say("Je récolte ${chunk.itemCode} pour ${chunk.requester}")
		val before = bank.contents()[chunk.itemCode] ?: 0
		val tile = movement.nearestTile(character, contentCode = spec.resource)
		production.work(character, tile, spec.product?.let { ProductionService.CraftSpec(it) })
		val banked = (bank.contents()[chunk.itemCode] ?: 0) - before
		if (banked > 0) bus.banked(chunk.id, banked)
		return true
	}

	/**
	 * The next OPEN chunk this character can serve, claimed atomically by id.
	 * The pool is shared: any gatherer may take any chunk its skill level
	 * covers, but it tries its role's own trade first ([affinity]) and only
	 * then the others, pool order as tie-break. A chunk an earlier claim lost
	 * to another character is skipped, not fatal. An unservable chunk stays
	 * OPEN for its 30-minute expiry: dropping it would just make the
	 * requester re-queue the same need.
	 */
	private suspend fun claimable(character: Character, ownProduct: String?): WorkChunk? {
		val role = CharacterRoster.byName(character.name)?.role
		val candidates = bus.queue().mapNotNull { chunk ->
			if (chunk.state != ChunkState.OPEN) return@mapNotNull null
			serveRank(character, ownProduct, chunk, role)?.let { chunk to it }
		}
		for ((chunk, _) in candidates.sortedBy { it.second }) {
			bus.claim(character.name, chunk.id)?.let { return it }
		}
		return null
	}

	/**
	 * How much [character] wants to serve [chunk]: null when it cannot serve
	 * it at all (its skill level is short, or the item is a monster drop the
	 * fighter supplies), otherwise the rank [affinity] gives the chunk's kind
	 * (0 = the role's own trade).
	 */
	private suspend fun serveRank(character: Character, ownProduct: String?, chunk: WorkChunk, role: CharacterRole?): Int? {
		if (chunk.itemCode == ownProduct) return 0
		val resource = costs.resourceDropping(chunk.itemCode) ?: return null
		val level = character.gatheringLevel(resource.skill)
		if (level < resource.level) {
			log.info(
				"{} leaves {} ×\"{}\" open: needs {} {} (has {}).",
				character.name, chunk.quantity, chunk.itemCode,
				resource.skill.name.lowercase(), resource.level, level,
			)
			return null
		}
		return role?.affinity(resource.skill) ?: 1
	}

	companion object {
		/** Levels under the crafter's lowest crafting level that trigger the hunt rule. */
		const val HUNT_GAP = 5

		/** Product units one bank-refinement pass makes at most: a bounded, bag-safe batch. */
		private const val REFINE_BATCH = 20
	}
}
