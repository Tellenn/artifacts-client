package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item

/**
 * The shared equipment-loadout seam: the wire slots the simulation accepts,
 * what each slot wears, and how a gear overlay changes a character snapshot.
 *
 * The simulation endpoint, the combat advisor and the gear plan all read their
 * slot list from here, so the front never sees two different definitions of a
 * loadout (roadmap #25).
 */
object GearLoadout {

	/**
	 * The equipment slots an overlay accepts, keyed by the wire name the front
	 * sends, valued by the item type each slot holds. Utility slots are not
	 * here: potion stacks travel separately.
	 */
	val SLOTS: Map<String, String> = linkedMapOf(
		"weapon" to "weapon",
		"rune" to "rune",
		"shield" to "shield",
		"helmet" to "helmet",
		"body_armor" to "body_armor",
		"leg_armor" to "leg_armor",
		"boots" to "boots",
		"ring1" to "ring",
		"ring2" to "ring",
		"amulet" to "amulet",
		"artifact1" to "artifact",
		"artifact2" to "artifact",
		"artifact3" to "artifact",
	)

	/** The item types a character can wear only once, whatever the bank holds. */
	private val UNIQUE_TYPES = setOf("artifact")

	/**
	 * Whether [type] is unique per character: the game gives three artifact
	 * slots and each must hold a different artifact (official equipment docs).
	 * Utilities are unique in the game too, but they are not equipment slots
	 * here.
	 */
	fun isUnique(type: String): Boolean = type in UNIQUE_TYPES

	/** The item code [character] wears in [slot], blank when the slot is empty. */
	fun wornCode(character: Character, slot: String): String = when (slot) {
		"weapon" -> character.weaponSlot
		"rune" -> character.runeSlot
		"shield" -> character.shieldSlot
		"helmet" -> character.helmetSlot
		"body_armor" -> character.bodyArmorSlot
		"leg_armor" -> character.legArmorSlot
		"boots" -> character.bootsSlot
		"ring1" -> character.ring1Slot
		"ring2" -> character.ring2Slot
		"amulet" -> character.amuletSlot
		"artifact1" -> character.artifact1Slot
		"artifact2" -> character.artifact2Slot
		"artifact3" -> character.artifact3Slot
		else -> error("unknown gear slot: $slot")
	}

	/**
	 * [base] with [overlay] applied: every named slot drops what it wears and
	 * gains the requested item, resolved through [catalog]. Slots left out keep
	 * the live loadout. An item that does not fit its slot is rejected.
	 */
	fun apply(base: Character, overlay: Map<String, String>, catalog: Map<String, Item>): Character {
		if (overlay.isEmpty()) return base
		overlay.forEach { (slot, code) ->
			val expected = requireNotNull(SLOTS[slot]) { "unknown gear slot '$slot'" }
			val item = requireNotNull(catalog[code]) { "unknown item \"$code\" for slot '$slot'" }
			require(item.type == expected) {
				"item '$code' is a ${item.type}, not a $expected ('$slot' slot)"
			}
		}
		val removed = overlay.keys.map { wornCode(base, it) }.filter { it.isNotBlank() }
		val added = overlay.values.filter { it.isNotBlank() }
		return GearEffects.withGear(
			base = base.withSlots(overlay),
			removed = removed.map(catalog::getValue),
			added = added.map(catalog::getValue),
		)
	}

	/**
	 * [this] with the overlay's slot codes written in: the effect arithmetic
	 * changes the stats, but callers that read the worn slots (the advisor's
	 * candidate pool) must see the overlaid item as worn, not the old one.
	 */
	private fun Character.withSlots(overlay: Map<String, String>): Character {
		var current = this
		overlay.forEach { (slot, code) ->
			current = when (slot) {
				"weapon" -> current.copy(weaponSlot = code)
				"rune" -> current.copy(runeSlot = code)
				"shield" -> current.copy(shieldSlot = code)
				"helmet" -> current.copy(helmetSlot = code)
				"body_armor" -> current.copy(bodyArmorSlot = code)
				"leg_armor" -> current.copy(legArmorSlot = code)
				"boots" -> current.copy(bootsSlot = code)
				"ring1" -> current.copy(ring1Slot = code)
				"ring2" -> current.copy(ring2Slot = code)
				"amulet" -> current.copy(amuletSlot = code)
				"artifact1" -> current.copy(artifact1Slot = code)
				"artifact2" -> current.copy(artifact2Slot = code)
				"artifact3" -> current.copy(artifact3Slot = code)
				else -> error("unknown gear slot: $slot")
			}
		}
		return current
	}
}
