package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.craftLevel
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.engine.PassObjective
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

/**
 * The starter activity a gatherer role runs, in priority order (roadmap #3):
 *
 *  1. **help the crew** — [PoolServe.serveChunk]: work a chunk of the shared
 *     material pool if one is live (#4) *and* the character's skill level
 *     covers the chunk's resource. The pool is free, so any gatherer able to
 *     serve a chunk may take it, and a chunk it cannot gather stays OPEN for
 *     its expiry instead of being locked. Its role's own trade comes first
 *     ([com.tellenn.artifacts.crew.CharacterRole.affinity]) — a miner takes
 *     ore before wood, but never refuses the wood when no ore is open;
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
	private val bank: BankService,
	private val benchmark: CraftingBenchmark,
	private val hunt: HuntFallback,
	private val planner: CraftPlanner,
	private val poolServe: PoolServe,
	private val deferred: DeferredResources,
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
		if (poolServe.serveChunk(current, spec, objective)) return true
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
	 * A recipe needing a resource the world currently defers
	 * ([DeferredResources]) is skipped too: the leveling ladder works the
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
		if (deferred.isEmpty()) return choices.firstOrNull()?.code
		return choices.firstOrNull { candidate ->
			deferred.deferredAmong(recipeResources(candidate.code)) == null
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
	 * resource whose window closed): the failing code is remembered
	 * ([DeferredResources]) so later passes pick a different recipe instead of
	 * retracing the dead one. Null also when the bag has no room for even
	 * one batch (the shared strict batch maths): the pass gathers instead,
	 * and the next pass crafts on a banked bag.
	 */
	private suspend fun craftForLevel(character: Character, product: String, objective: PassObjective): Character? {
		objective.say("Je fabrique $product pour monter de niveau")
		val recipe = craft.recipe(product)
		val perCraft = recipe.items.sumOf { it.quantity }
		check(perCraft > 0) { "\"$product\" lists no materials — its leveling batch cannot be sized." }
		val crafts = InventoryFill.batchesFitting(InventoryFill.roomBeforeUnload(character), perCraft)
		if (crafts <= 0) {
			log.info(
				"{} skips the leveling craft of \"{}\": no bag room for even one batch — gathering instead.",
				character.name, product,
			)
			return null
		}
		var current = character
		for (material in craft.materials(recipe, crafts)) {
			val resource = checkNotNull(costs.resourceDropping(material.code)) {
				"\"$product\" needs \"${material.code}\" but no resource drops it."
			}
			val tile = try {
				movement.nearestTile(current, contentCode = resource.code)
			} catch (noTiles: NoContentTilesException) {
				noTiles.contentCode?.let { deferred.defer(it) }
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
		val byBag = InventoryFill.batchesFitting(InventoryFill.freeSlots(character), perProduct)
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