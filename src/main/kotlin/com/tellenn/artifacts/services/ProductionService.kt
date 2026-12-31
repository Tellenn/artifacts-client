package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.SimpleItem
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The production cycle — the pilot jobs' bread and butter:
 *
 *  1. walk to the work position;
 *  2. harvest the tile's resource up to the unload threshold
 *     ([InventoryFill.target] — 80% of the bag), leaving room for the crafted
 *     output and the bank trip's loot;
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

	private val log = LoggerFactory.getLogger(ProductionService::class.java)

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
	 * the unload threshold ([InventoryFill.target] — 80% of the bag), whether
	 * or not [craftGoal] is given: the remaining slots are room for the
	 * crafted output and the loot the bank trip collects. When [craftGoal] is
	 * given, the materials it needs must already be in the inventory after
	 * gathering — a shortfall fails loudly before any craft action fires (the
	 * caller picked the position; the wrong resource there is a caller bug,
	 * not something to paper over with a game error).
	 */
	suspend fun work(character: Character, position: GameMap, craftGoal: CraftSpec? = null): Character {
		var current = movement.moveTo(character, position)
		current = gathering.gatherUntil(current, InventoryFill.target(current))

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
	 *
	 * [onProgress] receives the post-action character after **every** gather
	 * action and **every** bank trip of the run: the caller observes the
	 * carried units climb and drop without guessing. It cannot alter the run.
	 */
	suspend fun gather(
		character: Character,
		position: GameMap,
		itemCode: String,
		quantity: Int,
		onProgress: (Character) -> Unit = {},
	): Character {
		require(quantity > 0) { "Cannot gather $quantity × \"$itemCode\": the quantity must be positive." }
		var current = movement.moveTo(character, position)
		var banked = 0
		while (banked + carried(current, itemCode) < quantity) {
			if (!gathering.isNearFull(current)) {
				current = gathering.gather(current)
				onProgress(current)
				continue
			}
			val inBag = carried(current, itemCode)
			check(inBag > 0) {
				"A full inventory on \"${current.name}\" holds none of \"$itemCode\": the tile does not yield it."
			}
			banked += inBag
			current = movement.moveToNearestAvailableBank(current)
			current = bank.depositAll(current, depositGold = false)
			onProgress(current)
			current = movement.moveTo(current, position)
		}
		return current
	}

	/** How many units of [itemCode] the character carries (summed across slots). */
	private fun carried(character: Character, itemCode: String): Int = InventoryFill.carried(character, itemCode)

	/**
	 * Bank-first crafting (the deferred #8 follow-up): withdraw what the
	 * recipe still lacks at the nearest bank, craft [itemCode] at the matching
	 * workshop, then bank the products and the leftovers. The caller owns the
	 * material check — the bank must actually hold the materials, or the
	 * withdraw fails as a game error.
	 *
	 * The batch is capped by the bag: materials are counted in item units
	 * (the game's capacity), so a quantity whose shortfall does not fit is
	 * reduced instead of earning a 497; a single craft that cannot fit an
	 * empty bag fails loudly. Only the shortfall against what the character
	 * already carries is withdrawn.
	 *
	 * With [recycle] the products are broken down at the same workshop
	 * before banking (roadmap #16): the reclaimed materials go back to the
	 * bank and feed the next craft. Enhanced recycling is planned by
	 * [RecyclingService] and its gold is withdrawn up front — at the bank,
	 * before the craft — so every craft is followed by the enhanced recycle
	 * whenever the bank can pay for it.
	 */
	suspend fun craftFromBank(
		character: Character,
		itemCode: String,
		quantity: Int,
		recycle: Boolean = false,
	): Character {
		val recipe = craft.recipe(itemCode)
		var current = movement.moveToNearest(character, MapContentType.BANK)
		val batch = fitQuantity(current, recipe, itemCode, quantity)
		val shortfall = missingMaterials(current, recipe, batch)
		if (shortfall.isNotEmpty()) current = bank.withdraw(current, shortfall)
		val recyclePlan = if (recycle) recycling.plan(current, itemCode, batch, bankGold = bank.gold()) else null
		recyclePlan?.goldForEnhanced?.let { current = bank.withdrawGold(current, it) }
		current = movement.moveToNearest(current, MapContentType.WORKSHOP, craft.workshopCode(recipe))
		current = craft.craft(current, itemCode, batch)
		if (recyclePlan != null) {
			current = recycling.recycle(current, itemCode, batch, enhanced = recyclePlan.enhanced)
		}
		current = movement.moveToNearest(current, MapContentType.BANK)
		return bank.depositAll(current)
	}

	/**
	 * The largest quantity ≤ [quantity] whose material shortfall fits the
	 * bag, in item units. The requested quantity is kept when it fits;
	 * otherwise the bag's free units bound the batch (ignoring carried
	 * materials is conservative and always safe). A single craft that cannot
	 * fit fails loudly instead of the game's 497.
	 */
	private fun fitQuantity(character: Character, recipe: Craft, itemCode: String, quantity: Int): Int {
		val free = InventoryFill.freeSlots(character)
		if (missingMaterials(character, recipe, quantity).sumOf { it.quantity } <= free) return quantity
		val perCraft = recipe.items.sumOf { it.quantity }
		val fits = InventoryFill.batchesFitting(free, perCraft)
		check(fits > 0) {
			"Cannot craft \"$itemCode\" on \"${character.name}\": one craft needs $perCraft material unit(s), " +
				"the bag has $free free."
		}
		log.warn(
			"{}: crafting {} ×\"{}\" instead of {} — the bag holds room for one batch at a time.",
			character.name, fits, itemCode, quantity,
		)
		return fits
	}

	/** What the recipe still lacks for [quantity] crafts, per code, against what [character] carries. */
	private fun missingMaterials(character: Character, recipe: Craft, quantity: Int): List<SimpleItem> =
		craft.materials(recipe, quantity).mapNotNull { want ->
			val missing = want.quantity - carried(character, want.code)
			if (missing > 0) SimpleItem(code = want.code, quantity = missing) else null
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
}
