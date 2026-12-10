package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.SimpleItem
import org.springframework.stereotype.Service

/**
 * The production cycle — the pilot jobs' bread and butter:
 *
 *  1. walk to the work position;
 *  2. harvest the tile's resource: up to [CRAFT_FILL_PERCENT] of the bag when
 *     there is something to craft (the rest stays free for the crafted
 *     output), until full otherwise;
 *  3. when a craft goal is given: walk to the nearest workshop hosting that
 *     craft skill and make [CraftSpec.quantity] of [CraftSpec.itemCode];
 *  4. store everything — gathered materials, crafted items, loot — at the
 *     nearest bank.
 *
 * **High-level: it never calls the game API itself**, only the low-level
 * services ([MovementService], [GatheringService], [BankService],
 * [CraftService], [RecyclingService]). It takes the character's current data as given (the caller
 * owns freshness) and returns the post-bank character data.
 *
 * Fetching materials from the bank (gather-vs-withdraw) is deliberately NOT in
 * this version: the gather step is the only material source; the withdraw
 * primitive exists in [BankService] and a bank-first material strategy is a
 * follow-up.
 */
@Service
class ProductionService(
	private val movement: MovementService,
	private val gathering: GatheringService,
	private val bank: BankService,
	private val craft: CraftService,
	private val recycling: RecyclingService,
) {

	/** What to craft after gathering, if anything. */
	data class CraftSpec(
		val itemCode: String,
		/**
		 * How many to craft — an explicit number must already be coverable by
		 * the inventory (a shortfall fails loudly). `null` auto-sizes: as
		 * many as the gathered materials allow, which is what a continuous
		 * production loop wants (a fixed count would strand materials).
		 */
		val quantity: Int? = null,
	)

	/**
	 * One production pass for [character] at [position]. Gathering stops at
	 * [CRAFT_FILL_PERCENT] of the bag when [craftGoal] is given (room for the
	 * crafted output), at full otherwise. When [craftGoal] is given, the
	 * materials it needs must already be in the inventory after gathering —
	 * a shortfall fails loudly before any craft action fires (the caller
	 * picked the position; the wrong resource there is a caller bug, not
	 * something to paper over with a game error).
	 */
	suspend fun work(character: Character, position: GameMap, craftGoal: CraftSpec? = null): Character {
		var current = movement.moveTo(character, position)
		current = if (craftGoal == null) {
			gathering.gatherUntilFull(current)
		} else {
			gathering.gatherUntil(current, craftFillTarget(current))
		}

		if (craftGoal != null) {
			val recipe = craft.recipe(craftGoal.itemCode)
			val quantity = craftGoal.quantity ?: maxCraftable(current, recipe, craftGoal.itemCode)
			current = ensureMaterials(current, craft.materials(recipe, quantity))
			current = movement.moveToNearest(current, MapContentType.WORKSHOP, craft.workshopCode(recipe))
			current = craft.craft(current, craftGoal.itemCode, quantity)
		}

		current = movement.moveToNearest(current, MapContentType.BANK)
		return bank.depositAll(current)
	}

	/**
	 * The occupied-slot count a gather-then-craft pass stops at:
	 * [CRAFT_FILL_PERCENT] of the capacity, leaving the rest of the bag as
	 * room for the crafted output. At least one slot (a tiny bag still
	 * gathers) and never the whole bag (stopping short of full is the point).
	 */
	private fun craftFillTarget(character: Character): Int {
		val capacity = character.inventoryMaxItems
		val target = capacity * CRAFT_FILL_PERCENT / 100
		return target.coerceIn(1, (capacity - 1).coerceAtLeast(1))
	}

	/**
	 * How many crafts the inventory's present materials cover: the minimum
	 * over the recipe's materials of owned ÷ needed. Fails loudly when the
	 * recipe lists no materials (unbounded) or when nothing is craftable.
	 */
	private fun maxCraftable(character: Character, recipe: Craft, itemCode: String): Int {
		check(recipe.items.isNotEmpty()) {
			"The \"$itemCode\" recipe lists no materials — its quantity cannot be auto-sized."
		}
		val owned = character.inventory.filter { it.isOccupied }.groupBy({ it.code }, { it.quantity })
			.mapValues { (_, quantities) -> quantities.sum() }
		val craftable = recipe.items.minOf { (owned[it.code] ?: 0) / it.quantity }
		check(craftable > 0) {
			"Nothing to craft on \"${character.name}\": the inventory holds none of what \"$itemCode\" needs."
		}
		return craftable
	}

	/**
	 * Gather [quantity] units of [itemCode] at [position]. Whenever the
	 * inventory fills up, the pass goes to the nearest available bank
	 * ([MovementService.moveToNearestAvailableBank] — access conditions
	 * respected), deposits everything (gold stays: it may be what a bank's
	 * access costs) and walks back to [position] to keep gathering. The quota
	 * counts the whole run, banked bags included; the tail may still be in the
	 * inventory when it returns. Fails loudly when a full bag holds none of
	 * [itemCode] — the tile does not yield it, and looping would bank junk
	 * forever.
	 */
	suspend fun gather(
		character: Character,
		position: GameMap,
		itemCode: String,
		quantity: Int,
	): Character {
		require(quantity > 0) { "Cannot gather $quantity × \"$itemCode\": the quantity must be positive." }
		var current = movement.moveTo(character, position)
		var banked = 0
		while (banked + carried(current, itemCode) < quantity) {
			if (!gathering.isFull(current)) {
				current = gathering.gather(current)
				continue
			}
			val inBag = carried(current, itemCode)
			check(inBag > 0) {
				"A full inventory on \"${current.name}\" holds none of \"$itemCode\": the tile does not yield it."
			}
			banked += inBag
			current = movement.moveToNearestAvailableBank(current)
			current = bank.depositAll(current, depositGold = false)
			current = movement.moveTo(current, position)
		}
		return current
	}

	/** How many units of [itemCode] the character carries (summed across slots). */
	private fun carried(character: Character, itemCode: String): Int =
		character.inventory.filter { it.isOccupied && it.code == itemCode }.sumOf { it.quantity }

	/**
	 * Bank-first crafting (the deferred #8 follow-up): withdraw the recipe's
	 * full materials at the nearest bank, craft [quantity] of [itemCode] at
	 * the matching workshop, then bank the products and the leftovers. The
	 * caller owns the material check — the bank must actually hold the
	 * materials, or the withdraw fails as a game error.
	 *
	 * With [recycle] the products are broken down at the same workshop
	 * before banking (roadmap #16): the reclaimed materials go back to the
	 * bank and feed the next craft. Enhanced recycling is planned by
	 * [RecyclingService] and its gold is withdrawn up front, so the item is
	 * recycled with the better recovery whenever paying actually buys more.
	 */
	suspend fun craftFromBank(
		character: Character,
		itemCode: String,
		quantity: Int,
		recycle: Boolean = false,
	): Character {
		val recipe = craft.recipe(itemCode)
		var current = movement.moveToNearest(character, MapContentType.BANK)
		current = bank.withdraw(current, craft.materials(recipe, quantity))
		val recyclePlan = if (recycle) recycling.plan(current, itemCode, quantity) else null
		recyclePlan?.goldForEnhanced?.let { current = bank.withdrawGold(current, it) }
		current = movement.moveToNearest(current, MapContentType.WORKSHOP, craft.workshopCode(recipe))
		current = craft.craft(current, itemCode, quantity)
		if (recyclePlan != null) {
			current = recycling.recycle(current, itemCode, quantity, enhanced = recyclePlan.enhanced)
		}
		current = movement.moveToNearest(current, MapContentType.BANK)
		return bank.depositAll(current)
	}

	/**
	 * Fail loudly before crafting when the inventory misses part of [needed]
	 * (quantities summed per code across slots) — clearer than the game's
	 * "insufficient materials" error, and it costs no cooldown.
	 */
	private fun ensureMaterials(character: Character, needed: List<SimpleItem>): Character {
		val owned = character.inventory.filter { it.isOccupied }.groupBy({ it.code }, { it.quantity })
			.mapValues { (_, quantities) -> quantities.sum() }
		val missing = needed.mapNotNull { want ->
			val shortfall = want.quantity - (owned[want.code] ?: 0)
			if (shortfall > 0) "$shortfall × ${want.code}" else null
		}
		check(missing.isEmpty()) {
			"Cannot craft on \"${character.name}\": the inventory is missing ${missing.joinToString(", ")}."
		}
		return character
	}

	companion object {
		/**
		 * Share of the bag a gather-then-craft pass fills before crafting:
		 * the remaining fifth is room for the crafted output, so the craft
		 * starts on a bag that is not already full.
		 */
		const val CRAFT_FILL_PERCENT = 80
	}
}
