package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.craftLevel
import com.tellenn.artifacts.api.model.character.gatheringLevel
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.engine.WorkChunk
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.crew.affinity
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.BankStockShortfall
import com.tellenn.artifacts.services.CraftPlanner
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.CraftXp
import com.tellenn.artifacts.services.CraftingBenchmark
import com.tellenn.artifacts.services.HuntFallback
import com.tellenn.artifacts.services.InventoryFill
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.NoContentTilesException
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.TaskGearService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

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
 *  2. **hunt when the crafter is ahead** — if the character's own level (the
 *     combat equivalent) is [HUNT_GAP] levels under the crafter's lowest
 *     crafting level ([CraftingBenchmark]), the trade has outgrown the level
 *     gear, group-ups and raids rely on: run one task pass ([HuntFallback])
 *     to level the character instead;
 *  3. **level the job** — otherwise the default [Spec]: dress for the task
 *     (the bank's best wisdom gear), find the nearest tile hosting the
 *     resource, then one [ProductionService] pass — gather until the bag is
 *     full, craft the product if any (auto-sized to the bag), bank everything.
 *     When the product's recipe no longer teaches at the character's level
 *     (the XP level penalty zeroes it), the pass trades it for the best
 *     XP-giving recipe of the skill it can gather
 *     ([CraftPlanner.gatherLevelChoices]) and works that instead: a level-12
 *     woodcutter saws spruce, not ash.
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
	private val planner: CraftPlanner,
) {

	private val log = LoggerFactory.getLogger(ResourceProduction::class.java)

	/**
	 * Resource codes the world currently exposes no tiles for — an event-only
	 * resource whose window closed (e.g. `strange_rocks` outside the "Strange
	 * Apparition" hour). Remembered until restart, like the bus remembers its
	 * chunks: work needing one of them is deferred (the chunk released, the
	 * pass moving on to its other lanes) instead of re-claimed every pass to
	 * fail on the same missing tile.
	 */
	private val resourcesWithoutTiles: MutableSet<String> = ConcurrentHashMap.newKeySet()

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

	/**
	 * One pass for the character [name] on [spec], a work chunk, or a hunt; ends banked either way.
	 *
	 * [gatherDefault] false skips only the final raw gather of [spec]'s resource
	 * (chunk work, the hunt rule and bank-first refinement still run): a caller
	 * whose bank already covers the material must not harvest more of it.
	 * Returns whether the pass did any work.
	 */
	suspend fun pass(
		name: String,
		spec: Spec,
		objective: PassObjective = PassObjective.NONE,
		gatherDefault: Boolean = true,
	): Boolean {
		var current = gameApi.docs.characters.get(name)
		current = taskGear.equipWisdomGear(current)
		if (serveChunk(current, spec, objective)) return true
		if (shouldHunt(current)) {
			objective.say("Je fais une tâche pour rattraper mon niveau")
			hunt.work(current)
			return true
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
		if (refined) return true
		val leveling = levelingProduct(current, spec)
		if (leveling != null) {
			// Null = the leveling craft was skipped (a material's resource has
			// no tiles in the world right now): the pass falls through to its
			// default gather instead of failing.
			if (craftForLevel(current, leveling, objective) != null) return true
		}
		if (!gatherDefault) {
			log.info("{}: the bank already covers \"{}\" — skipping the default gather.", name, spec.resource)
			return false
		}
		objective.say(
			when (spec.product) {
				null -> "Je récolte ${spec.resource}"
				else -> "Je récolte ${spec.resource} pour fabriquer ${spec.product}"
			},
		)
		val tile = movement.nearestTile(current, contentCode = spec.resource)
		production.work(current, tile, spec.product?.let { ProductionService.CraftSpec(it) })
		return true
	}

	/**
	 * The product to level [spec]'s craft skill with when the spec's own
	 * product no longer teaches anything (its recipe is more than ten levels
	 * below the skill, so [CraftXp] rounds it to zero): the best XP-per-second
	 * recipe of that skill whose materials this character can gather
	 * ([CraftPlanner.gatherLevelChoices]). Null while the product still grants
	 * XP, or when nothing better is reachable — the pass keeps its default.
	 *
	 * A recipe needing a resource with no tiles in the world right now (see
	 * [resourcesWithoutTiles]) is skipped too: the leveling ladder works the
	 * next best recipe instead of re-picking the dead one every pass.
	 */
	private suspend fun levelingProduct(character: Character, spec: Spec): String? {
		val product = spec.product ?: return null
		val recipe = runCatching { craft.recipe(product) }.getOrNull() ?: return null
		val skill = recipe.skill ?: return null
		val units = recipe.items.sumOf { it.quantity }
		val xp = CraftXp.perCraft(recipe.level ?: 0, character.craftLevel(skill), units, character.wisdom)
		if (xp > 0) return null
		val choices = planner.gatherLevelChoices(character, skill)
		if (resourcesWithoutTiles.isEmpty()) return choices.firstOrNull()?.code
		return choices.firstOrNull { candidate ->
			recipeResources(candidate.code).none { it in resourcesWithoutTiles }
		}?.code
	}

	/**
	 * Craft [product] for its XP: one quota per material, gathered at its own
	 * resource tile ([ProductionService.gather] banks whenever the bag fills),
	 * then the batch is crafted bank-first and the products banked. The next
	 * pass re-plans, so leveling climbs the recipe ladder as the skill grows.
	 *
	 * Returns null — the caller falls back to its default gather — when a
	 * material's resource has no tiles in the world right now (an event
	 * resource whose window closed): the failing code is remembered so later
	 * passes pick a different recipe instead of retracing the dead one.
	 */
	private suspend fun craftForLevel(character: Character, product: String, objective: PassObjective): Character? {
		objective.say("Je fabrique $product pour monter de niveau")
		val recipe = craft.recipe(product)
		val perCraft = recipe.items.sumOf { it.quantity }
		check(perCraft > 0) { "\"$product\" lists no materials — its leveling batch cannot be sized." }
		val crafts = maxOf(1, InventoryFill.target(character) / perCraft)
		var current = character
		for (material in craft.materials(recipe, crafts)) {
			val resource = checkNotNull(costs.resourceDropping(material.code)) {
				"\"$product\" needs \"${material.code}\" but no resource drops it."
			}
			val tile = try {
				movement.nearestTile(current, contentCode = resource.code)
			} catch (noTiles: NoContentTilesException) {
				noTiles.contentCode?.let { resourcesWithoutTiles += it }
				log.info(
					"{} skips the leveling craft of \"{}\": resource \"{}\" has no tiles in the world (event resource gone?) — gathering instead.",
					character.name, product, noTiles.contentCode,
				)
				return null
			}
			current = production.gather(current, tile, material.code, material.quantity)
		}
		current = movement.moveToNearest(current, MapContentType.BANK)
		current = bank.depositAll(current)
		return production.craftFromBank(current, product, crafts)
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
	 * The hunt rule: [HUNT_GAP] or more levels between the crafter's crafting
	 * benchmark and the character's own level (the combat equivalent) means
	 * the character cannot supply anything the crew can use yet, so levelling
	 * the job is replaced by a task pass.
	 */
	private suspend fun shouldHunt(character: Character): Boolean {
		val level = character.level
		val benchmarkLevel = benchmark.lowestCraftingLevel()
		val gap = benchmarkLevel - level
		if (gap < HUNT_GAP) return false
		log.info(
			"{} is {} level(s) behind the crafter (character level {} vs {}) — hunting tasks to catch up.",
			character.name, gap, level, benchmarkLevel,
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
	 * spans several passes, the lock persists across passes), or the next
	 * OPEN one it can actually gather ([claimable]). [fallback] is the pass's
	 * own spec when it has one: a chunk asking for its product is served by
	 * it.
	 *
	 * The pass is bounded by the chunk's remaining need (quantity − banked −
	 * carried), not by the bag: a small chunk costs a small pass. Delivery is
	 * reported from the character's own snapshots ([ChunkDelivery]), never
	 * from the shared bank's delta.
	 *
	 * No claim-time bank check: the open work already mirrors the
	 * requester's *current* shortfall (reconciled from the bank at queue
	 * time, #4), and the crafter no longer self-gathers what it delegates
	 * — so a covered chunk cannot be claimed in the first place, and a
	 * chunk's supply is bounded by its own quantity.
	 *
	 * A chunk whose needed resource has no tiles in the world right now
	 * (an event-only resource whose window closed) is never worked to
	 * failure: it is deferred — the lock released with its progress kept,
	 * the resource remembered until restart — and false returned, so the
	 * pass falls through to its other lanes.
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

		var current = character
		val delivery = ChunkDelivery(bus, chunk)
		delivery.observe(current)
		val carried = InventoryFill.carried(current, chunk.itemCode)
		val remaining = chunk.remaining(carried)
		// gather's quota is a total to hold, carried units included: the chunk's
		// whole need, not the remaining new units.
		val need = (chunk.quantity - chunk.banked).coerceAtLeast(0)

		// A resource the world exposes no tiles for right now can be gathered
		// by no one (an event-only resource whose window closed): defer the
		// chunk — never work it to failure. The lock is released (an
		// interrupted chunk is unclaimed, not orphaned) and the resource is
		// remembered, so this pass falls through to its other work and later
		// passes do not re-claim the same dead chunk.
		if (remaining > 0) {
			deferredResource(chunk.itemCode, crafted = spec.product == chunk.itemCode)?.let { resource ->
				defer(character.name, chunk, resource)
				return false
			}
		}

		log.info(
			"{} works {}'s chunk: {}/{} ×\"{}\" banked, {} left after what it carries.",
			character.name, chunk.requester, chunk.banked, chunk.quantity, chunk.itemCode, remaining,
		)
		objective.say("Je récolte ${chunk.itemCode} pour ${chunk.requester}")

		try {
			if (remaining > 0) {
				current = if (spec.product == chunk.itemCode) {
					serveCrafts(current, chunk.itemCode, remaining, delivery)
				} else {
					val tile = movement.nearestTile(current, contentCode = spec.resource)
					production.gather(current, tile, chunk.itemCode, need, delivery::observe)
				}
			}
		} catch (noTiles: NoContentTilesException) {
			// The resource's tiles vanished between the guard and the gather
			// (the event window just closed): bank whatever this pass already
			// gathered — a full bag must never strand the work — then defer
			// like the guard above.
			current = movement.moveToNearest(current, MapContentType.BANK)
			current = bank.depositAll(current)
			delivery.observe(current)
			defer(character.name, chunk, noTiles.contentCode)
			return false
		}

		current = movement.moveToNearest(current, MapContentType.BANK)
		current = bank.depositAll(current)
		delivery.observe(current)
		return true
	}

	/**
	 * Serve a chunk of a crafted item: gather the materials of at most
	 * [remaining] crafts, make one batch from the bag, and let [delivery]
	 * report the products as they land.
	 *
	 * The batch is sized so its materials stay under the bag's unload
	 * threshold (`(target - occupied) / perCraft`): a mid-gather bank trip
	 * would deposit materials the craft then lacks. When the bag leaves no
	 * room for one craft, the pass banks and ends; the next pass starts on an
	 * empty bag. Surplus materials are banked by the caller.
	 */
	private suspend fun serveCrafts(
		character: Character,
		product: String,
		remaining: Int,
		delivery: ChunkDelivery,
	): Character {
		val recipe = craft.recipe(product)
		val perCraft = recipe.items.sumOf { it.quantity }
		check(perCraft > 0) { "\"$product\" lists no materials — its chunk cannot be sized." }
		val room = (InventoryFill.target(character) - InventoryFill.occupied(character)).coerceAtLeast(0)
		val crafts = minOf(remaining, room / perCraft)
		if (crafts <= 0) return character

		var current = character
		for (material in craft.materials(recipe, crafts)) {
			val resource = checkNotNull(costs.resourceDropping(material.code)) {
				"\"$product\" needs \"${material.code}\" but no resource drops it."
			}
			val tile = movement.nearestTile(current, contentCode = resource.code)
			current = production.gather(current, tile, material.code, material.quantity, delivery::observe)
		}
		val craftable = recipe.items.minOf { InventoryFill.carried(current, it.code) / it.quantity }
		val batch = minOf(crafts, craftable)
		if (batch > 0) {
			current = movement.moveToNearest(current, MapContentType.WORKSHOP, craft.workshopCode(recipe))
			current = craft.craft(current, product, batch)
			delivery.observe(current)
		}
		return current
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
	 * it at all (its skill level is short, the item is a monster drop the
	 * fighter supplies, or a needed resource has no tiles in the world right
	 * now), otherwise the rank [affinity] gives the chunk's kind (0 = the
	 * role's own trade).
	 */
	private suspend fun serveRank(character: Character, ownProduct: String?, chunk: WorkChunk, role: CharacterRole?): Int? {
		if (chunk.itemCode == ownProduct) {
			// The character's own crafted product: claimable unless one of its
			// recipe's resources is deferred — claiming it would just release
			// it again every pass.
			deferredResource(chunk.itemCode, crafted = true)?.let { resource ->
				log.info(
					"{} leaves {} ×\"{}\" open: resource \"{}\" has no tiles in the world.",
					character.name, chunk.quantity, chunk.itemCode, resource,
				)
				return null
			}
			return 0
		}
		val resource = costs.resourceDropping(chunk.itemCode) ?: return null
		if (resource.code in resourcesWithoutTiles) {
			log.info(
				"{} leaves {} ×\"{}\" open: resource \"{}\" has no tiles in the world.",
				character.name, chunk.quantity, chunk.itemCode, resource.code,
			)
			return null
		}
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

	/**
	 * Release [chunk] for [characterName] — progress kept, the chunk stays
	 * OPEN for its expiry (an interrupted chunk is unclaimed, not orphaned) —
	 * and remember [resource] as tile-less so later passes do not re-claim
	 * work that needs it, until restart.
	 */
	private fun defer(characterName: String, chunk: WorkChunk, resource: String?) {
		resource?.let { resourcesWithoutTiles += it }
		log.info(
			"{} releases the chunk of {} ×\"{}\": resource \"{}\" has no tiles in the world (event resource gone?) — deferring.",
			characterName, chunk.quantity, chunk.itemCode, resource,
		)
		bus.release(chunk.id)
	}

	/**
	 * The deferred resource a chunk of [itemCode] needs — a code the world
	 * currently exposes no tiles for ([resourcesWithoutTiles]) — or null when
	 * the chunk is servable. A crafted product ([crafted]) needs any of its
	 * recipe materials' resources; a raw item its own dropper. Free while
	 * nothing is deferred.
	 */
	private suspend fun deferredResource(itemCode: String, crafted: Boolean): String? {
		if (resourcesWithoutTiles.isEmpty()) return null
		val needed = if (crafted) {
			recipeResources(itemCode)
		} else {
			listOfNotNull(costs.resourceDropping(itemCode)?.code)
		}
		return needed.firstOrNull { it in resourcesWithoutTiles }
	}

	/** The resource codes dropping the materials of [product]'s recipe — what gathering a crafted product needs. */
	private suspend fun recipeResources(product: String): List<String> =
		craft.recipe(product).items.mapNotNull { costs.resourceDropping(it.code)?.code }

	companion object {
		/** Levels under the crafter's lowest crafting level that trigger the hunt rule. */
		const val HUNT_GAP = 5

		/** Product units one bank-refinement pass makes at most: a bounded, bag-safe batch. */
		private const val REFINE_BATCH = 20
	}
}
