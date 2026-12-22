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

/**
 * Keeps a character's consumable stock up from the shared bank:
 *
 * - **teleport potions are travel stock** ([TravelStock]) — a deposit keeps
 *   up to two of each kind and every bank visit tops them back up (see
 *   [BankService]), so movement (#14) always has a potion to weigh;
 * - **food is fight stock** (§22 consumes it when recovering) - a fighter on
 *   a fighting task takes the bank's best food before walking to the monster,
 *   when it carries none;
 * - **potions are the alchemist's reserve** (roadmap #21) - the bank keeps
 *   every kind at its target, and a kind under half is brewed back up. Food
 *   has no reserve here: the alchemist cooks what the bank offers.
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
	 * others.
	 */
	private val restockingPotions = ConcurrentHashMap<String, Int>()

	/**
	 * Bank the bag while keeping the travel stock: [BankService.depositAll]
	 * keeps up to two teleport potions of each kind and tops them back up to
	 * [TravelStock.PER_KIND] from the bank (bank stock and free bag units
	 * allowing). Kept as the named intent of the task-completion path.
	 * Returns the post-withdraw character, parked at the bank.
	 */
	suspend fun bankAndRestockTeleports(character: Character, depositGold: Boolean = true): Character =
		bank.depositAll(character, depositGold)

	/**
	 * Take food for a fighting task: when the character carries no food it can
	 * use, one stack of the bank's highest-heal usable food (up to
	 * [FOOD_TARGET] units). Walks to the nearest bank only when the bank
	 * actually has usable food. Returns the
	 * post-withdraw character (the snapshot untouched when there is nothing to
	 * take).
	 *
	 * Usability is checked here, at the withdrawal: a food above the fighter's
	 * level would only be refused by the game (496) when eaten between fights.
	 */
	suspend fun provisionFood(character: Character): Character {
		val food = catalog.food()
		if (food.isEmpty()) return character
		val usable = food.filterValues { conditionsMet(character, it.item.conditions) != false }
		if (character.inventory.any { it.isOccupied && it.code in usable }) return character
		if (InventoryFill.freeSlots(character) <= 0) return character
		val banked = bank.contents()
		val best = usable.values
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
	 * The hysteresis bookkeeping after one brew attempt: a landed batch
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

	companion object {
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
