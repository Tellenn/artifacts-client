package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.craftLevel
import com.tellenn.artifacts.api.model.character.gatheringLevel
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.engine.WorkPool
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

/**
 * The one material-acquisition ladder (audit Phase 2b): where a craft's
 * materials come from. It is the production [MaterialCrafter] — the
 * crafter's gear needs and grind ([CraftProgressionService]), the potion
 * stock (#21), the achievement worker (#15) and a manual craft order all
 * run through it instead of re-implementing sourcing.
 *
 * A shortfall is resolved cheapest-first:
 *  1. **refine from the bank** — a missing intermediate (a copper bar, a
 *     plank) is crafted from banked raw materials before anyone is asked
 *     to gather more;
 *  2. **delegate** what the crew produces, in chunks (#4, the pool) — the
 *     open chunks always mirror the current need, a gatherer locks one at
 *     a time, and the craft waits for the bank (over-gathering stops
 *     here);
 *  3. **gather or merchant-buy** the rest ([acquireOwn]) — the crafter
 *     gathers what he can himself, and a material nobody produces at all
 *     is bought from an NPC merchant when one sells it (#11), grinding
 *     the merchant's currency first when it is a gatherable item.
 *
 * **Cooking only consumes the bank**: a cooking recipe (and the whole chain
 * that serves it) never delegates to the crew, gathers or buys from a
 * merchant — it cooks only from ingredients already banked (eggs, meat,
 * fish). A shortfall gives up (null) and the next pass retries once stock
 * is there.
 *
 * **High-level: it never calls the game action API itself**, only the
 * low-level services ([MovementService], [BankService],
 * [GatheringService]) plus [ProductionService.craftFromBank] and the
 * [CraftPlanner].
 */
@Service
class CraftSourcing(
	private val craft: CraftService,
	private val planner: CraftPlanner,
	private val costs: MaterialCostEstimator,
	private val movement: MovementService,
	private val bank: BankService,
	private val gathering: GatheringService,
	private val production: ProductionService,
	private val merchant: MerchantService,
	private val pool: WorkPool,
) : MaterialCrafter {

	private val log = LoggerFactory.getLogger(CraftSourcing::class.java)

	/**
	 * Materials abandoned for this process: a merchant price the bank could
	 * not pay. Crafts needing one are dropped without a retry — chasing money
	 * we don't have every pass is pointless; a restart re-evaluates them.
	 */
	private val abandonedMaterials: MutableSet<String> = ConcurrentHashMap.newKeySet()

	/**
	 * Craft [quantity] of [itemCode] with the ladder's full material
	 * strategy (bank first, refine, delegate what the crew produces, gather
	 * or merchant-buy the rest). Null when the materials cannot be acquired
	 * this pass. The achievement worker (#15) reuses it so an objective
	 * never re-implements the ladder.
	 */
	override suspend fun craft(character: Character, itemCode: String, quantity: Int): Character? =
		craftWithMaterials(character, itemCode, quantity, allowGather = true)

	/** Whether [character]'s own skill can craft [code] at all (a recipe exists and the level is met). */
	suspend fun canCraft(character: Character, code: String): Boolean {
		val recipe = runCatching { craft.recipe(code) }.getOrNull() ?: return false
		val skill = recipe.skill ?: return false
		val level = recipe.level ?: return false
		return character.craftLevel(skill) >= level
	}

	/**
	 * Craft [quantity] of [itemCode]: withdraw the recipe's materials from
	 * the bank, craft at the workshop, bank the products. With [recycle] the
	 * products are recycled at the workshop first (leveling crafts, #16).
	 *
	 * When the bank is short and [allowGather], the shortfall is resolved
	 * through the ladder (see the class doc); [bankOnly] carries a caller's
	 * bank-only decision down the refinement chain. Otherwise it gives up
	 * (null). [resolving] is the recipe chain in progress, so a cyclic
	 * recipe never recurses forever. The material check is local, so the
	 * bank withdraw cannot fail as a game error.
	 */
	suspend fun craftWithMaterials(
		character: Character,
		itemCode: String,
		quantity: Int,
		allowGather: Boolean,
		recycle: Boolean = false,
		resolving: MutableSet<String> = mutableSetOf(),
		goal: String = itemCode,
		bankOnly: Boolean = false,
	): Character? {
		val recipe = craft.recipe(itemCode)
		// Cooking leaves the ingredients another trade also crafts with, so a
		// shared material is never consumed by food.
		if (recipe.skill == CraftSkill.COOKING &&
			recipe.items.any { planner.usedOutside(it.code, CraftSkill.COOKING) }
		) {
			log.info(
				"{}: \"{}\" needs an ingredient another trade uses too — cooking skips it.",
				character.name, itemCode,
			)
			return null
		}
		val bankOnlyChain = bankOnly || recipe.skill == CraftSkill.COOKING
		val needed = craft.materials(recipe, quantity)
		var current = character
		var missing = shortfalls(needed)
		if (missing.any { it.first in abandonedMaterials }) return null

		if (missing.isNotEmpty() && allowGather) {
			refineMissing(current, missing, resolving, goal, bankOnlyChain)?.let {
				current = it
				missing = shortfalls(needed)
			}
			if (missing.any { it.first in abandonedMaterials }) return null
		}
		if (missing.isNotEmpty()) {
			if (!allowGather) return null
			// Cooking never leaves the bank: no delegation, no gathering and no
			// merchant buy for its ingredients.
			if (bankOnlyChain) return null
			val (mine, theirs) = missing.partition { producerOf(it.first) == null }

			// The crew covers the delegatable shortfall in chunks — we do NOT
			// also gather it ourselves: over-gathering stops here. The craft
			// waits for the chunks to bank.
			theirs.forEach { (code, quantity) ->
				pool.queueWork(
					requester = current.name,
					itemCode = code,
					quantity = quantity,
					wake = producerOf(code),
					goal = goal,
				)
			}
			if (theirs.isNotEmpty()) {
				log.info(
					"{}: {} of \"{}\" delegated to the crew in chunks — waiting for the bank.",
					current.name, missing.sumOf { it.second }, missing.map { it.first }.distinct(),
				)
				return null
			}

			current = acquireOwn(current, mine, goal) ?: return null
		}
		return production.craftFromBank(current, itemCode, quantity, recycle = recycle)
	}

	/** What [needed] still lacks against the bank, as code → shortfall. */
	private suspend fun shortfalls(needed: List<SimpleItem>): List<Pair<String, Int>> {
		val stock = bank.contents()
		return needed.mapNotNull { want ->
			val shortfall = want.quantity - (stock[want.code] ?: 0)
			if (shortfall > 0) want.code to shortfall else null
		}
	}

	/**
	 * Refine the [missing] materials the bank can already pay for: every
	 * shortfall that is itself craftable at the crafter's skill level is
	 * crafted through the same ladder (its own inputs may refine, delegate or
	 * be gathered in turn). [resolving] breaks recipe cycles.
	 *
	 * Returns the post-bank character when at least one intermediate was
	 * crafted, null when none was (nothing refinable, or all of it is waiting
	 * on the crew): the outer craft then falls through to its usual
	 * delegation/gathering. [bankOnly] carries the outer craft's sourcing
	 * decision into the intermediates, so a cooking chain stays bank-only too.
	 */
	private suspend fun refineMissing(
		character: Character,
		missing: List<Pair<String, Int>>,
		resolving: MutableSet<String>,
		goal: String,
		bankOnly: Boolean,
	): Character? {
		var current = character
		var refined = false
		for ((code, shortfall) in missing) {
			if (code in resolving || !canCraft(current, code)) continue
			resolving += code
			val crafted = try {
				craftWithMaterials(
					current, code, shortfall,
					allowGather = true, resolving = resolving, goal = goal, bankOnly = bankOnly,
				)
			} finally {
				resolving -= code
			}
			if (crafted != null) {
				current = crafted
				refined = true
			}
		}
		return if (refined) current else null
	}

	/**
	 * Acquire the [missing] materials nobody in the crew produces: gather
	 * what the crafter can gather himself, buy the rest from an NPC merchant
	 * (grinding the merchant's currency first when that is a gatherable
	 * item). Null when one material can be neither gathered nor bought.
	 */
	private suspend fun acquireOwn(character: Character, missing: List<Pair<String, Int>>, goal: String): Character? {
		var current = character
		val toGather = mutableListOf<Pair<String, Int>>()
		for ((code, quantity) in missing) {
			val resource = costs.resourceDropping(code)
			if (resource != null && current.gatheringLevel(resource.skill) >= resource.level) {
				toGather += code to quantity
				continue
			}
			current = buyFromMerchant(current, code, quantity, goal) ?: return null
		}
		if (toGather.isEmpty()) return current
		return gatherMaterials(current, toGather)
	}

	/**
	 * Buy [quantity] of [code] from a merchant (#11). When the currency is
	 * short: a currency item is ground like any material (delegated when a
	 * crew member produces it, gathered by the crafter otherwise) and the
	 * purchase retried; a gold shortfall cannot be ground yet, so the pass
	 * gives up on it.
	 */
	private suspend fun buyFromMerchant(character: Character, code: String, quantity: Int, goal: String): Character? {
		val offer = merchant.offerFor(character, code, quantity) ?: return null
		var current = character
		val shortfall = merchant.currencyShortfall(current, offer, quantity)
		if (shortfall != null) {
			val (currency, amount) = shortfall
			if (currency == MerchantService.GOLD) {
				abandonedMaterials += code
				log.info(
					"{}: \"{}\" is sold for {} gold but the bank is short {} — abandoning the crafts that need it until restart.",
					current.name, code, offer.total(quantity), amount,
				)
				return null
			}
			val producer = producerOf(currency)
			if (producer != null) {
				pool.queueWork(
					requester = current.name,
					itemCode = currency,
					quantity = amount,
					wake = producer,
					goal = goal,
				)
				log.info(
					"{}: the merchant's currency \"{}\" is delegated to the crew ({} ×) before buying \"{}\".",
					current.name, currency, amount, code,
				)
				return null
			}
			val resource = costs.resourceDropping(currency)
			if (resource == null || current.gatheringLevel(resource.skill) < resource.level) return null
			current = gatherMaterials(current, listOf(currency to amount)) ?: return null
		}
		return merchant.buy(current, offer, quantity)
	}

	/**
	 * The roster member best placed to produce a material: the gatherer of
	 * its resource, the fighter when only monsters drop it
	 * ([RoamingCombatService] grinds it), null when nobody does (fishing
	 * today): those stay the crafter's own to gather.
	 *
	 * It is only the **wake hint** of queued work now: the chunk itself is a
	 * free pool entry that any character able to serve it may claim.
	 */
	private suspend fun producerOf(code: String): String? {
		val skill = costs.resourceDropping(code)?.skill
		if (skill == null) {
			val droppedByMonster = costs.droppedByMonster(code)
			return if (droppedByMonster) CharacterRoster.byRole(CharacterRole.FIGHTER)?.name else null
		}
		val role = when (skill) {
			GatheringSkill.MINING -> CharacterRole.MINER
			GatheringSkill.WOODCUTTING -> CharacterRole.WOODWORKER
			GatheringSkill.ALCHEMY -> CharacterRole.ALCHEMIST_COOK
			GatheringSkill.FISHING -> return null
		}
		return CharacterRoster.byRole(role)?.name
	}

	/**
	 * Gather the [missing] materials (code to shortfall) ourselves at the
	 * nearest resource tiles, when the crafter's gathering skill suffices —
	 * monster drops and over-leveled resources return null (not
	 * self-gatherable).
	 *
	 * The bag is banked whenever it nears full (the shared unload threshold,
	 * [InventoryFill]) and the tile is walked back to: the byproducts that
	 * fill the bag while chasing a rare drop no longer strand the demand, and
	 * a bag already full on entry is emptied before gathering. A full bag that
	 * yielded none of [code] since the last bank means the tile does not drop
	 * it: give up instead of banking junk forever. The gathered units end up
	 * in the bank, so the following bank-first craft finds them.
	 */
	private suspend fun gatherMaterials(character: Character, missing: List<Pair<String, Int>>): Character? {
		var current = character
		for ((code, quantity) in missing) {
			val resource = costs.resourceDropping(code)
				?: return null
			val level = current.gatheringLevel(resource.skill)
			if (level < resource.level) return null

			val tile = movement.nearestTile(current, contentCode = resource.code)
			var stashed = 0
			var carried = InventoryFill.carried(current, code)
			var lastBanked = -1
			while (stashed + carried < quantity) {
				if (InventoryFill.isNearFull(current)) {
					if (lastBanked >= 0 && stashed + carried == lastBanked) {
						log.warn(
							"{}: the bag filled before gathering {} ×\"{}\" — giving up on this demand.",
							current.name, quantity, code,
						)
						return null
					}
					stashed += carried
					current = movement.moveToNearestAvailableBank(current)
					current = bank.depositAll(current)
					carried = InventoryFill.carried(current, code)
					lastBanked = stashed
					current = movement.moveTo(current, tile)
					continue
				}
				current = movement.moveTo(current, tile)
				current = gathering.gather(current)
				carried = InventoryFill.carried(current, code)
			}
		}
		current = movement.moveToNearest(current, MapContentType.BANK)
		return bank.depositAll(current)
	}
}
