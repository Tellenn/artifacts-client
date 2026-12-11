package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character

/**
 * The bag-fill policy every loop shares: a character unloads at
 * [UNLOAD_PERCENT] of its capacity instead of squeezing the last slot, so no
 * action ever fires on a bag the game then rejects (497 "inventory is full")
 * and there is always room for the action's output (a craft's product, a
 * fight's loot, a bank withdrawal).
 *
 * The "unload" is the job's own end-of-pass routine: process what can be
 * processed (craft), then store everything at the bank. Slots are counted as
 * occupied stacks ([com.tellenn.artifacts.api.model.shared.InventorySlot.isOccupied]) —
 * the live API lists empty slots too, they are free space.
 */
object InventoryFill {

	/** The fill percentage that triggers an unload trip. */
	const val UNLOAD_PERCENT: Int = 80

	/** Occupied inventory slots (empty listed slots are free space). */
	fun occupied(character: Character): Int = character.inventory.count { it.isOccupied }

	/** Free inventory slots. */
	fun freeSlots(character: Character): Int =
		(character.inventoryMaxItems - occupied(character)).coerceAtLeast(0)

	/**
	 * The occupied-slot count that triggers an unload: [UNLOAD_PERCENT] of the
	 * capacity, never zero and never the whole bag when more than one slot
	 * exists (a craft or a fight still needs room to put its output).
	 */
	fun target(character: Character): Int {
		val capacity = character.inventoryMaxItems
		if (capacity <= 1) return capacity.coerceAtLeast(0)
		return (capacity * UNLOAD_PERCENT / 100).coerceIn(1, capacity - 1)
	}

	/** Whether the character reached the unload threshold. */
	fun isNearFull(character: Character): Boolean = occupied(character) >= target(character)
}
