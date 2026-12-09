package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.SimpleItem
import org.springframework.stereotype.Service

/**
 * Keeps a character's consumable stock up from the shared bank:
 *
 * - **teleport potions are travel stock** — banking keeps them in the bag
 *   and tops every kind back up to [TELEPORTS_PER_KIND], so movement (#14)
 *   always has a potion to weigh;
 * - **food is fight stock** (§22 will consume it) — a fighter on a fighting
 *   task takes the bank's best food before walking to the monster, when it
 *   carries none.
 *
 * **High-level: it never calls the game action API itself** — only
 * [BankService] (deposit/withdraw, bank reads) and [MovementService] (the
 * bank trip). The bank is the hand-off, like everywhere else.
 */
@Service
class ConsumableStockService(
	private val bank: BankService,
	private val movement: MovementService,
	private val catalog: ConsumableCatalog,
) {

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
		if (wanted.isNotEmpty()) current = bank.withdraw(current, wanted)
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
	}
}
