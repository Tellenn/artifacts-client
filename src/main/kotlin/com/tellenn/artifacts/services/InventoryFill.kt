package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character

/**
 * The bag-fill policy every loop shares: a character unloads at
 * [UNLOAD_PERCENT] of its capacity instead of squeezing the last unit, so no
 * action ever fires on a bag the game then rejects (497 "inventory is full")
 * and there is always room for the action's output (a craft's product, a
 * fight's loot, a bank withdrawal).
 *
 * Capacity is counted in **item units**, not slots: the live API stacks many
 * units in one slot (a slot carries a quantity) and `inventory_max_items`
 * caps the summed quantities a character carries. Counting occupied slots
 * under-reported a bag full of stacks, so the unload never triggered and the
 * next action hit the game's 497.
 */
object InventoryFill {

	/** The fill percentage that triggers an unload trip. */
	const val UNLOAD_PERCENT: Int = 80

	/** Carried item units: the summed quantities of the occupied slots. */
	fun occupied(character: Character): Int =
		character.inventory.filter { it.isOccupied }.sumOf { it.quantity }

	/**
	 * Units of [itemCode] carried across every slot: a stack counts its whole
	 * quantity, and the empty slots the API lists contribute nothing.
	 */
	fun carried(character: Character, itemCode: String): Int =
		character.inventory.filter { it.isOccupied && it.code == itemCode }.sumOf { it.quantity }

	/** Free item units in the bag. */
	fun freeSlots(character: Character): Int =
		(character.inventoryMaxItems - occupied(character)).coerceAtLeast(0)

	/**
	 * The carried-unit count that triggers an unload: [UNLOAD_PERCENT] of the
	 * capacity, never zero and never the whole bag when more than one unit
	 * fits (a craft or a fight still needs room to put its output).
	 */
	fun target(character: Character): Int {
		val capacity = character.inventoryMaxItems
		if (capacity <= 1) return capacity.coerceAtLeast(0)
		return (capacity * UNLOAD_PERCENT / 100).coerceIn(1, capacity - 1)
	}

	/** Whether the character reached the unload threshold. */
	fun isNearFull(character: Character): Boolean = occupied(character) >= target(character)
}
