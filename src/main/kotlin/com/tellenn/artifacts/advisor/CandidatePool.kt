package com.tellenn.artifacts.advisor

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.craftLevel
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.services.GearScoring
import com.tellenn.artifacts.simulation.EquippedPotion
import com.tellenn.artifacts.simulation.PotionEffect

/** What the bank can pay of an item's recipe. */
data class ItemAvailability(
	/** False when the bank read failed: the stock is unknown, not empty. */
	val known: Boolean,
	/** What the shared bank holds, empty when unknown. */
	val stock: Map<String, Int>,
	/** Direct recipe materials the bank cannot cover, empty when it can. */
	val missing: Map<String, Int>,
) {
	val craftableNow: Boolean get() = known && missing.isEmpty()

	companion object {
		/** A bank read that failed: the advisor still ranks, it just cannot promise materials. */
		val UNKNOWN = ItemAvailability(known = false, stock = emptyMap(), missing = emptyMap())
	}
}

/**
 * One item the advisor may propose, already resolved against the character:
 * the slot it would take, what it would replace there, and whether the bank can
 * pay for it.
 */
data class CraftCandidate(
	val item: Item,
	/** The equipment slot it would occupy; null for a potion stack. */
	val slot: String?,
	/** The worn item it would replace in [slot]; null when the slot is empty or unknown. */
	val replaces: Item?,
	val availability: ItemAvailability,
	/** Equipped units: always 1 for equipment, the simulated stack for a potion. */
	val quantity: Int = 1,
) {
	val isPotion: Boolean get() = slot == null

	/** What a set may hold at most once: one slot group, or one potion code. */
	val group: String get() = slot?.let(::slotGroup) ?: item.code

	/** Stable identity across runs: the seed and tie-break input. */
	val key: String get() = if (slot == null) item.code else "${item.code}@$slot"

	val craftableNow: Boolean get() = availability.craftableNow
}

/** The slot group two equipment pieces share when they compete (both rings, all artifacts). */
fun slotGroup(slot: String): String = when (slot) {
	"ring1", "ring2" -> "ring"
	"artifact1", "artifact2", "artifact3" -> "artifact"
	else -> slot
}

/**
 * Builds the advisor's candidate pool from the crew's craftable items: what
 * the character can use in a fight (equipment slots and combat potions), what
 * the crew can actually craft (recipe known, skill level sufficient), what is
 * not already owned, and the best few per slot group.
 */
class CandidatePool(

	/** Kept per slot group after pre-ranking: diversity across slots, bounds within one. */
	private val maxPerGroup: Int = DEFAULT_MAX_PER_GROUP,
) {

	fun build(
		character: Character,
		monster: Monster,
		items: List<Item>,
		/** The shared bank, or null when its read failed (availability unknown). */
		bank: Map<String, Int>?,
		onlyCraftableNow: Boolean = false,
	): List<CraftCandidate> {
		val catalog = items.associateBy { it.code }
		val worn = wornCodes(character).toSet()
		return items
			.mapNotNull { item -> candidate(item, character, monster, catalog, worn, bank) }
			.filter { !onlyCraftableNow || it.craftableNow }
			.groupBy { it.group }
			.flatMap { (_, group) -> group.sortedWith(bestFirst(monster)).take(maxPerGroup) }
			.sortedWith(compareBy({ it.group }, { it.key }))
	}

	private fun candidate(
		item: Item,
		character: Character,
		monster: Monster,
		catalog: Map<String, Item>,
		worn: Set<String>,
		bank: Map<String, Int>?,
	): CraftCandidate? {
		if (!craftable(item, character)) return null
		if (item.code in worn || (bank?.get(item.code) ?: 0) > 0) return null

		val slot: String? = if (isCombatPotion(item)) {
			null
		} else {
			slotsForType(item.type)?.let { assignSlot(character, it, catalog) } ?: return null
		}
		return CraftCandidate(
			item = item,
			slot = slot,
			replaces = slot?.let { catalog[wornCode(character, it)] },
			availability = availability(item, bank),
			quantity = if (slot == null) POTION_STACK else 1,
		)
	}

	/** A potion the simulator models (food and teleport utilities decode to nothing usable). */
	private fun isCombatPotion(item: Item): Boolean =
		item.subtype == POTION_SUBTYPE &&
			EquippedPotion.fromItem(item, 1).effects.any { it !is PotionEffect.Unsupported }

	/** Potions are utility items the simulator actually models (food and teleports are not). */
	private fun slotsForType(type: String): List<String>? = when (type) {
		"weapon" -> listOf("weapon")
		"rune" -> listOf("rune")
		"shield" -> listOf("shield")
		"helmet" -> listOf("helmet")
		"body_armor" -> listOf("body_armor")
		"leg_armor" -> listOf("leg_armor")
		"boots" -> listOf("boots")
		"ring" -> listOf("ring1", "ring2")
		"amulet" -> listOf("amulet")
		"artifact" -> listOf("artifact1", "artifact2", "artifact3")
		else -> null
	}

	/**
	 * Where a multi-slot item goes: the first empty slot, else the slot whose worn
	 * piece is weakest (ties keep slot order, so the choice is deterministic).
	 */
	private fun assignSlot(
		character: Character,
		slots: List<String>,
		catalog: Map<String, Item>,
	): String? {
		slots.firstOrNull { wornCode(character, it).isBlank() }?.let { return it }
		return slots.minBy { slot -> catalog[wornCode(character, slot)]?.let { GearScoring.combat(it) } ?: 0 }
	}

	/** A recipe the crew knows and the character's crafting level covers. */
	private fun craftable(item: Item, character: Character): Boolean {
		val craft = item.craft ?: return false
		val skill = craft.skill ?: return false
		return craft.items.isNotEmpty() && character.craftLevel(skill) >= (craft.level ?: 1)
	}

	private fun availability(item: Item, bank: Map<String, Int>?): ItemAvailability {
		val materials = item.craft?.items.orEmpty()
		if (bank == null) {
			return ItemAvailability(
				known = false,
				stock = emptyMap(),
				missing = materials.associate { it.code to it.quantity },
			)
		}
		val missing = materials.mapNotNull { material ->
			val short = material.quantity - (bank[material.code] ?: 0)
			if (short > 0) material.code to short else null
		}.toMap()
		return ItemAvailability(known = true, stock = bank, missing = missing)
	}

	/** The per-group order: how much the item helps THIS fight, then a stable code tie-break. */
	private fun bestFirst(monster: Monster): Comparator<CraftCandidate> =
		compareByDescending<CraftCandidate> { it.potionScore(monster) }.thenBy { it.key }

	private fun CraftCandidate.potionScore(monster: Monster): Int =
		if (!isPotion) GearScoring.combatAgainst(item, monster)
		else EquippedPotion.fromItem(item, quantity).effects
			.filterNot { it is PotionEffect.Unsupported }
			.sumOf { effect -> effect.value() }

	private fun PotionEffect.value(): Int = when (this) {
		is PotionEffect.Restore -> hp
		is PotionEffect.SplashRestore -> hp
		is PotionEffect.BoostDamage -> percent
		is PotionEffect.BoostResistance -> percent
		is PotionEffect.BoostHp -> hp
		is PotionEffect.Antipoison -> amount
		is PotionEffect.Unsupported -> 0
	}

	/** The character's worn item codes across every equipment and utility slot, blanks skipped. */
	private fun wornCodes(character: Character): List<String> = EQUIPMENT_SLOTS.map { wornCode(character, it) }
		.filter { it.isNotBlank() } +
		listOf(character.utility1Slot, character.utility2Slot).filter { it.isNotBlank() }

	/** The code worn in one equipment slot of [character]. */
	private fun wornCode(character: Character, slot: String): String = when (slot) {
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
		else -> error("unknown equipment slot: $slot")
	}

	companion object {
		/** Best few per slot group: enough to find a winner, small enough to stay bounded. */
		const val DEFAULT_MAX_PER_GROUP = 8

		/** Units of a potion in a simulated stack: a working loadout, not one sip. */
		const val POTION_STACK = 5

		/** The item subtype every potion carries, whatever its item type. */
		private const val POTION_SUBTYPE = "potion"

		private val EQUIPMENT_SLOTS = listOf(
			"weapon", "rune", "shield", "helmet", "body_armor", "leg_armor", "boots",
			"ring1", "ring2", "amulet", "artifact1", "artifact2", "artifact3",
		)
	}
}
