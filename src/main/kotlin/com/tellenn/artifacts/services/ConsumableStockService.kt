package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

/** The outcome of one potion-stock restock attempt: what was planned and whether the brew landed. */
data class PotionRestock(
	val code: String,
	val kind: PotionKind,
	val stock: Int,
	val target: Int,
	val quantity: Int,
	val brewed: Boolean,
)

/** The outcome of one food-stock restock attempt: what was planned and whether the cook landed. */
data class FoodRestock(
	val code: String,
	val stock: Int,
	val target: Int,
	val quantity: Int,
	val cooked: Boolean,
)

/**
 * Keeps a character's consumable stock up from the shared bank:
 *
 * - **teleport potions are travel stock** — banking keeps them in the bag
 *   and tops every kind back up to [TELEPORTS_PER_KIND], so movement (#14)
 *   always has a potion to weigh;
 * - **food is fight stock** (§22 consumes it when recovering) — a fighter on
 *   a fighting task takes the bank's best food before walking to the monster,
 *   when it carries none;
 * - **potions are the alchemist's reserve** (roadmap #21) — the bank keeps
 *   every kind at its target, and a kind under half is brewed back up;
 * - **food is the same reserve** (#21/#22) — every cookable food is kept at
 *   its target from banked ingredients (wolf meat) or freshly fished ones,
 *   so the fighter always finds something to eat.
 *
 * **High-level: it never calls the game action API itself** — only
 * [BankService] (deposit/withdraw, bank reads), [MovementService] (the bank
 * trip) and, for brewing, the [MaterialCrafter] passed by the caller. The bank
 * is the hand-off, like everywhere else.
 */
@Service
class ConsumableStockService(
	private val bank: BankService,
	private val movement: MovementService,
	private val catalog: ConsumableCatalog,
) {

	private val log = LoggerFactory.getLogger(ConsumableStockService::class.java)

	/**
	 * Kinds mid-restock (code → consecutive failed brews): once a kind drops
	 * under half, it keeps being brewed until its target, not just until the
	 * first batch pushes it back over half. In memory only (a restart resumes
	 * from the half trigger); a kind that cannot be brewed
	 * [MAX_RESTOCK_MISSES] times in a row is released so it never starves the
	 * others. Food keeps its own tracker, same policy.
	 */
	private val restockingPotions = ConcurrentHashMap<String, Int>()
	private val restockingFood = ConcurrentHashMap<String, Int>()

	/**
	 * Bank the bag while keeping the teleport potions, then withdraw each
	 * teleport kind up to [TELEPORTS_PER_KIND] (bank stock allowing, free bag
	 * slots allowing). A character already carrying more than the target
	 * keeps the surplus: banking never removes potions. Returns the
	 * post-withdraw character, parked at the bank.
	 */
	suspend fun bankAndRestockTeleports(character: Character, depositGold: Boolean = true): Character {
		val stock = catalog.teleportPotions()
		var current = bank.depositAll(character, depositGold, keep = stock.keys)
		if (stock.isEmpty()) return current

		val carried = carriedQuantities(current)
		val banked = bank.contents()
		val free = freeSlots(current)
		val wanted = stock.keys.mapNotNull { code ->
			val missing = TELEPORTS_PER_KIND - (carried[code] ?: 0)
			val available = banked[code] ?: 0
			val quantity = minOf(missing, available)
			if (quantity > 0) SimpleItem(code, quantity) else null
		}.take(free)
		if (wanted.isNotEmpty()) current = bank.withdraw(current, wanted, keep = stock.keys)
		return current
	}

	/**
	 * Take food for a fighting task: when the character carries none, one stack
	 * of the bank's highest-heal food (up to [FOOD_TARGET] units). Walks to the
	 * nearest bank only when the bank actually has food. Returns the
	 * post-withdraw character (the snapshot untouched when there is nothing to
	 * take).
	 */
	suspend fun provisionFood(character: Character): Character {
		val food = catalog.food()
		if (food.isEmpty()) return character
		if (character.inventory.any { it.isOccupied && it.code in food }) return character
		if (freeSlots(character) <= 0) return character
		val banked = bank.contents()
		val best = food.values
			.filter { (banked[it.item.code] ?: 0) > 0 }
			.maxByOrNull { it.heal }
			?: return character
		val quantity = minOf(FOOD_TARGET, banked.getValue(best.item.code))
		val atBank = movement.moveToNearest(character, MapContentType.BANK)
		return bank.withdraw(atBank, listOf(SimpleItem(best.item.code, quantity)))
	}

	/**
	 * One potion-stock pass (roadmap #21): when a craftable potion is under
	 * its target and either under half or mid-restock, brew the most depleted
	 * kind through [brewer] (the crafter's material ladder: bank first,
	 * delegate what the crew produces, gather or buy the rest). At most
	 * [MAX_CRAFTS_PER_PASS] are brewed, further bounded by what the bank can
	 * pay right now; with no material in the bank the full batch is requested
	 * so the ladder acquires it ahead.
	 *
	 * Returns the attempt, or null when nothing needs restocking. The product
	 * is banked by the brewer, so the next pass sees the new stock.
	 */
	suspend fun restockPotions(character: Character, brewer: MaterialCrafter): PotionRestock? {
		val potions = catalog.potions()
		if (potions.isEmpty()) return null
		val stock = bank.contents()
		val need = PotionStockPlanner.next(stock, potions, { code ->
			craftable(character, potions.getValue(code).item)
		}, restockingPotions.keys) ?: return null

		val covered = need.potion.item.craft?.items
			?.minOfOrNull { (stock[it.code] ?: 0) / it.quantity } ?: 1
		val quantity = when {
			covered <= 0 -> minOf(need.missing, MAX_CRAFTS_PER_PASS)
			else -> minOf(need.missing, MAX_CRAFTS_PER_PASS, covered)
		}
		val after = brewer.craft(character, need.code, quantity)
		updateRestocking(restockingPotions, need.code, need.stock, need.target, quantity, after != null)
		log.info(
			"{}: \"{}\" stock {}/{} is {} half — brewing {} ({}).",
			character.name, need.code, need.stock, need.target,
			if (need.stock * 2 < need.target) "under" else "being refilled past",
			quantity, if (after != null) "banked" else "materials pending",
		)
		return PotionRestock(need.code, need.kind, need.stock, need.target, quantity, brewed = after != null)
	}

	/**
	 * One food-stock pass (roadmap #21): cook the most useful food that is
	 * under its target and either under half or mid-restock, through [cook]
	 * (the same material ladder as brewing: banked ingredients first, then
	 * fishing/gathering the shortfall). Banked ingredients make a recipe
	 * preferred, so wolf meat sitting in the bank is cooked before a fish
	 * that still has to be caught.
	 *
	 * Returns the attempt, or null when nothing needs cooking. The product is
	 * banked by the cook, so the next pass sees the new stock.
	 */
	suspend fun restockFood(character: Character, cook: MaterialCrafter): FoodRestock? {
		val foods = catalog.food()
		if (foods.isEmpty()) return null
		val stock = bank.contents()
		val need = FoodStockPlanner.next(
			stock, foods,
			canCook = { code -> craftable(character, foods.getValue(code).item) },
			hasMaterials = { code ->
				foods.getValue(code).item.craft?.items?.all { (stock[it.code] ?: 0) > 0 } == true
			},
			restocking = restockingFood.keys,
		) ?: return null

		val covered = need.food.item.craft?.items
			?.minOfOrNull { (stock[it.code] ?: 0) / it.quantity } ?: 1
		val quantity = when {
			covered <= 0 -> minOf(need.missing, MAX_CRAFTS_PER_PASS)
			else -> minOf(need.missing, MAX_CRAFTS_PER_PASS, covered)
		}
		val after = cook.craft(character, need.code, quantity)
		updateRestocking(restockingFood, need.code, need.stock, FoodStockPlanner.TARGET, quantity, after != null)
		log.info(
			"{}: food \"{}\" stock {}/{} is {} half — cooking {} ({}).",
			character.name, need.code, need.stock, FoodStockPlanner.TARGET,
			if (need.stock * 2 < FoodStockPlanner.TARGET) "under" else "being refilled past",
			quantity, if (after != null) "banked" else "materials pending",
		)
		return FoodRestock(need.code, need.stock, FoodStockPlanner.TARGET, quantity, cooked = after != null)
	}

	/**
	 * The hysteresis bookkeeping after one brew/cook attempt: a landed batch
	 * that misses the target keeps the kind in [tracker]; a failed one counts
	 * a miss and releases the kind after [MAX_RESTOCK_MISSES] so the others
	 * get their turn.
	 */
	private fun updateRestocking(
		tracker: MutableMap<String, Int>,
		code: String,
		stock: Int,
		target: Int,
		quantity: Int,
		crafted: Boolean,
	) {
		if (!crafted) {
			val misses = (tracker[code] ?: 0) + 1
			if (misses >= MAX_RESTOCK_MISSES) tracker.remove(code) else tracker[code] = misses
			return
		}
		if (stock + quantity >= target) tracker.remove(code) else tracker[code] = 0
	}

	/** Whether the character's own levels can craft [item] (recipe known, skill level met). */
	private fun craftable(character: Character, item: Item): Boolean {
		val recipe = item.craft ?: return false
		val level = when (recipe.skill) {
			CraftSkill.ALCHEMY -> character.alchemyLevel
			CraftSkill.COOKING -> character.cookingLevel
			else -> return false
		}
		return level >= (recipe.level ?: 0)
	}

	/** Carried quantity per item code (stacks merged). */
	private fun carriedQuantities(character: Character): Map<String, Int> =
		character.inventory.filter { it.isOccupied }
			.groupBy({ it.code }, { it.quantity })
			.mapValues { (_, quantities) -> quantities.sum() }

	/** Free inventory slots (the bag is counted in stacks, as everywhere else). */
	private fun freeSlots(character: Character): Int =
		(character.inventoryMaxItems - character.inventory.count { it.isOccupied }).coerceAtLeast(0)

	companion object {
		/** Teleport potions of each kind a character keeps for travel. */
		const val TELEPORTS_PER_KIND = 2

		/** Units of the best food taken for one fighting task. */
		const val FOOD_TARGET = 10

		/**
		 * Potion units one restock pass brews at most: a bounded withdraw and
		 * pass length, the next pass continues toward the target.
		 */
		const val MAX_CRAFTS_PER_PASS = 20

		/**
		 * Consecutive failed brews after which a kind mid-restock is released:
		 * materials pending is a wait, but a kind that can never brew must not
		 * keep the alchemist from the others.
		 */
		const val MAX_RESTOCK_MISSES = 3
	}
}
