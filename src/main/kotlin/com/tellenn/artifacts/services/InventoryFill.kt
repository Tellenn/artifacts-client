package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character

/**
 * The bag-fill policy every loop shares: a character unloads at
 * [UNLOAD_PERCENT] of its capacity instead of squeezing the last unit, so no
 * action ever fires on a bag the game then rejects (497 "inventory is full")
 * and there is always room for the action's output (a craft's product, a
 * fight's loot, a bank withdrawal).
 *
 * It also owns the **batch maths** — how many crafts fit a bag — with one
 * doctrine: a flow that cannot hold even one batch is told so ([batchesFitting]
 * returns zero, strict) and banks or skips instead of forcing a doomed
 * demand. Every sizing site goes through here, never its own divide.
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

	/**
	 * Room (in item units) a batch may take in without crossing the unload
	 * threshold: gathering into it still leaves the pass below the trip.
	 */
	fun roomBeforeUnload(character: Character): Int =
		(target(character) - occupied(character)).coerceAtLeast(0)

	/**
	 * How many crafts of [perCraftUnits] item units each fit in [room] —
	 * **strictly zero when not even one fits** (owner doctrine, 2026-12-31):
	 * the caller banks or skips instead of demanding a batch the bag cannot
	 * hold. A non-positive [perCraftUnits] is a caller bug to check loudly
	 * before this, not a divide to survive; it sizes zero here.
	 */
	fun batchesFitting(room: Int, perCraftUnits: Int): Int =
		if (perCraftUnits <= 0) 0 else room / perCraftUnits
}
