package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.support.sampleCharacter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared loadout seam: one slot list for the simulation, the advisor and
 * the gear plan, and the overlay rule that only named slots change.
 */
class GearLoadoutTest {

	private val cloud = sampleCharacter(name = "Cloud", weaponSlot = "wooden_stick").copy(
		ring1Slot = "copper_ring",
		attackFire = 10,
		maxHp = 100,
		hp = 100,
	)

	private val catalog = mapOf(
		"wooden_stick" to item("wooden_stick", "weapon", SimpleEffect("attack_fire", 10, "A stick.")),
		"iron_sword" to item("iron_sword", "weapon", SimpleEffect("attack_fire", 110, "A sword.")),
		"copper_ring" to item("copper_ring", "ring", SimpleEffect("hp", 5, "A ring.")),
		"copper_ore" to item("copper_ore", "resource"),
	)

	@Test
	fun `the slot table is the 13 equipment slots in canonical order`() {
		assertEquals(
			listOf(
				"weapon", "rune", "shield", "helmet", "body_armor", "leg_armor", "boots",
				"ring1", "ring2", "amulet", "artifact1", "artifact2", "artifact3",
			),
			GearLoadout.SLOTS.keys.toList(),
		)
		assertEquals("ring", GearLoadout.SLOTS.getValue("ring2"))
		assertEquals("artifact", GearLoadout.SLOTS.getValue("artifact3"))
	}

	@Test
	fun `artifacts are unique per character, other gear types are not`() {
		assertTrue(GearLoadout.isUnique("artifact"))
		assertFalse(GearLoadout.isUnique("ring"))
		assertFalse(GearLoadout.isUnique("weapon"))
	}

	@Test
	fun `the worn code reads every slot of the character`() {
		assertEquals("wooden_stick", GearLoadout.wornCode(cloud, "weapon"))
		assertEquals("copper_ring", GearLoadout.wornCode(cloud, "ring1"))
		assertEquals("", GearLoadout.wornCode(cloud, "ring2"))
	}

	@Test
	fun `an overlay swaps only the named slots`() {
		val dressed = GearLoadout.apply(cloud, mapOf("weapon" to "iron_sword"), catalog)

		assertEquals(110, dressed.attackFire, "the stick's 10 is removed, the sword's 110 added")
		assertEquals("copper_ring", dressed.ring1Slot, "an unnamed slot keeps what it wears")
		assertEquals(100, dressed.maxHp, "the ring's HP is untouched")
	}

	@Test
	fun `an overlay on an empty slot adds the item without removing anything`() {
		val dressed = GearLoadout.apply(cloud, mapOf("ring2" to "copper_ring"), catalog)

		assertEquals("copper_ring", dressed.ring2Slot, "the slot code follows the overlay")
		assertEquals(105, dressed.maxHp, "the added ring's 5 HP applies once")
	}

	@Test
	fun `an overlay writes the chosen codes into their slots`() {
		val dressed = GearLoadout.apply(cloud, mapOf("weapon" to "iron_sword"), catalog)

		assertEquals("iron_sword", dressed.weaponSlot)
		assertEquals("copper_ring", dressed.ring1Slot, "an untouched slot keeps its code")
	}

	@Test
	fun `the same code in two slots counts twice`() {
		val dressed = GearLoadout.apply(cloud, mapOf("ring1" to "copper_ring", "ring2" to "copper_ring"), catalog)

		assertEquals(105, dressed.maxHp, "the worn ring is swapped for the same item and the second one adds +5")
	}

	@Test
	fun `an empty overlay returns the character untouched`() {
		assertEquals(cloud, GearLoadout.apply(cloud, emptyMap(), catalog))
	}

	@Test
	fun `an unknown slot is rejected`() {
		assertFailsWith<IllegalArgumentException> {
			GearLoadout.apply(cloud, mapOf("utility1" to "copper_ring"), catalog)
		}
	}

	@Test
	fun `an item that does not fit its slot is rejected`() {
		val failure = assertFailsWith<IllegalArgumentException> {
			GearLoadout.apply(cloud, mapOf("weapon" to "copper_ore"), catalog)
		}
		assertTrue(failure.message.orEmpty().contains("weapon"), "the message names the slot")
	}

	@Test
	fun `an unknown item code is rejected`() {
		assertFailsWith<IllegalArgumentException> {
			GearLoadout.apply(cloud, mapOf("weapon" to "missing_sword"), catalog)
		}
	}

	private fun item(code: String, type: String, effect: SimpleEffect? = null) = Item(
		name = code,
		code = code,
		level = 1,
		type = type,
		subtype = "",
		description = "A scripted item.",
		tradeable = true,
		effects = listOfNotNull(effect),
	)
}
