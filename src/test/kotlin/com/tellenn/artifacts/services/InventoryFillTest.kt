package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.support.sampleCharacter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InventoryFillTest {

	/** A character with [occupied] filled slots out of [capacity], the rest listed empty. */
	private fun character(occupied: Int, capacity: Int = 20): Character = sampleCharacter(
		name = "Kepo",
		inventory = (0 until capacity).map { slot ->
			if (slot < occupied) {
				InventorySlot(slot = slot, code = "item_$slot", quantity = 1)
			} else {
				InventorySlot(slot = slot, code = "", quantity = 0)
			}
		},
	).copy(inventoryMaxItems = capacity)

	@Test
	fun `the unload threshold is 80 percent of the capacity`() {
		assertEquals(16, InventoryFill.target(character(0, capacity = 20)))
		assertEquals(4, InventoryFill.target(character(0, capacity = 5)))
		assertEquals(80, InventoryFill.target(character(0, capacity = 100)))
	}

	@Test
	fun `a tiny bag never targets the whole capacity`() {
		assertEquals(1, InventoryFill.target(character(0, capacity = 2)))
		assertEquals(1, InventoryFill.target(character(0, capacity = 1)), "a one-slot bag cannot stop short")
	}

	@Test
	fun `near-full starts at the threshold, not before`() {
		assertFalse(InventoryFill.isNearFull(character(15, capacity = 20)), "15 of 20 is 75%, under the threshold")
		assertTrue(InventoryFill.isNearFull(character(16, capacity = 20)), "16 of 20 is exactly 80%")
		assertTrue(InventoryFill.isNearFull(character(20, capacity = 20)))
	}

	@Test
	fun `empty listed slots are free space, not load`() {
		val half = character(occupied = 3, capacity = 10)
		assertEquals(3, InventoryFill.occupied(half))
		assertEquals(7, InventoryFill.freeSlots(half))
	}

	@Test
	fun `a stack counts its whole quantity against the capacity`() {
		val stacked = sampleCharacter(
			name = "Kepo",
			inventory = listOf(InventorySlot(slot = 0, code = "ash_wood", quantity = 95)),
		).copy(inventoryMaxItems = 100)

		assertEquals(95, InventoryFill.occupied(stacked), "one slot can hold a whole stack of units")
		assertEquals(5, InventoryFill.freeSlots(stacked))
		assertTrue(InventoryFill.isNearFull(stacked), "95 of 100 units is past the 80% threshold")
	}

	@Test
	fun `the item-level carried count sums stacks and ignores empty slots`() {
		val character = sampleCharacter(
			name = "Kepo",
			inventory = listOf(
				InventorySlot(slot = 0, code = "iron_ore", quantity = 17),
				InventorySlot(slot = 1, code = "iron_ore", quantity = 24),
				InventorySlot(slot = 2, code = "ash_wood", quantity = 5),
				InventorySlot(slot = 3, code = "", quantity = 0),
			),
		)

		assertEquals(41, InventoryFill.carried(character, "iron_ore"), "two stacks of the same item add up")
		assertEquals(5, InventoryFill.carried(character, "ash_wood"))
		assertEquals(0, InventoryFill.carried(character, "copper"), "an absent item is zero, not an error")
	}

	@Test
	fun `room before unload is the threshold minus what is already carried`() {
		assertEquals(
			16,
			InventoryFill.roomBeforeUnload(character(0, capacity = 20)),
			"an empty bag has the whole threshold as room",
		)
		assertEquals(6, InventoryFill.roomBeforeUnload(character(10, capacity = 20)))
		assertEquals(0, InventoryFill.roomBeforeUnload(character(16, capacity = 20)), "a bag at the threshold has no room")
		assertEquals(0, InventoryFill.roomBeforeUnload(character(20, capacity = 20)), "a full bag never reports negative room")
	}

	@Test
	fun `batch maths are strict - not even one craft is zero`() {
		assertEquals(5, InventoryFill.batchesFitting(room = 16, perCraftUnits = 3))
		assertEquals(2, InventoryFill.batchesFitting(room = 16, perCraftUnits = 8), "the divide floors, never rounds up")
		assertEquals(0, InventoryFill.batchesFitting(room = 2, perCraftUnits = 3), "two free units cannot hold one three-unit craft")
		assertEquals(0, InventoryFill.batchesFitting(room = 0, perCraftUnits = 1), "no room is no batch, never one forced craft")
		assertEquals(0, InventoryFill.batchesFitting(room = 10, perCraftUnits = 0), "a zero-unit craft sizes zero, not a crash")
	}
}
