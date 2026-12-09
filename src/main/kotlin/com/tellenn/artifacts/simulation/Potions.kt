package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.shared.SimpleEffect

/** The character's utility slots as (item code, equipped quantity), blanks skipped. */
fun Character.utilityStacks(): List<Pair<String, Int>> =
	listOf(utility1Slot to utility1SlotQuantity, utility2Slot to utility2SlotQuantity)
		.filter { (code, _) -> code.isNotBlank() }

/** The four combat elements, as the game names them in effect codes and fight logs. */
enum class Element(val code: String) {
	FIRE("fire"),
	EARTH("earth"),
	WATER("water"),
	AIR("air"),
}

/**
 * One effect carried by an equipped utility potion, decoded from the item's
 * effect codes (upstream truth: the item catalog, e.g. `health_potion` carries
 * `restore` 100, `fire_boost_potion` carries `boost_dmg_fire` 12).
 */
sealed interface PotionEffect {
	/** Restores [hp] HP at the start of the turn when more than half the HP is lost. */
	data class Restore(val hp: Int) : PotionEffect

	/** Ally-only restore — not simulated in 1v1 fights. */
	data class SplashRestore(val hp: Int) : PotionEffect

	/** Adds [percent] to the element's damage bonus at fight start, for the whole fight. */
	data class BoostDamage(val element: Element, val percent: Int) : PotionEffect

	/** Adds [percent] to the element's resistance at fight start, for the whole fight. */
	data class BoostResistance(val element: Element, val percent: Int) : PotionEffect

	/** Adds [hp] to the max HP pool at fight start, for the whole fight. */
	data class BoostHp(val hp: Int) : PotionEffect

	/** Removes poison at the start of the character's turn while poisoned — drunk when it triggers. */
	data class Antipoison(val amount: Int) : PotionEffect

	/** Any other effect (teleport potions, food utilities, …) — ignored by the engine. */
	data class Unsupported(val code: String) : PotionEffect
}

/**
 * One equipped utility potion — the character's loadout for a fight: what the
 * item's effects do and how many copies sit in the utility slot. The engine
 * drinks from this stack; every simulated battle starts with the full stack.
 */
data class EquippedPotion(
	val name: String,
	val code: String,
	val effects: List<PotionEffect>,
	val quantity: Int,
) {
	companion object {
		/** Decodes a catalog [item] with its equipped [quantity] into engine terms. */
		fun fromItem(item: Item, quantity: Int): EquippedPotion = EquippedPotion(
			name = item.name,
			code = item.code,
			effects = item.effects.map(::decode),
			quantity = quantity,
		)

		private fun decode(effect: SimpleEffect): PotionEffect = when (effect.code) {
			"restore" -> PotionEffect.Restore(effect.value)
			"splash_restore" -> PotionEffect.SplashRestore(effect.value)
			"boost_dmg_fire" -> PotionEffect.BoostDamage(Element.FIRE, effect.value)
			"boost_dmg_earth" -> PotionEffect.BoostDamage(Element.EARTH, effect.value)
			"boost_dmg_water" -> PotionEffect.BoostDamage(Element.WATER, effect.value)
			"boost_dmg_air" -> PotionEffect.BoostDamage(Element.AIR, effect.value)
			"boost_res_fire" -> PotionEffect.BoostResistance(Element.FIRE, effect.value)
			"boost_res_earth" -> PotionEffect.BoostResistance(Element.EARTH, effect.value)
			"boost_res_water" -> PotionEffect.BoostResistance(Element.WATER, effect.value)
			"boost_res_air" -> PotionEffect.BoostResistance(Element.AIR, effect.value)
			"boost_hp" -> PotionEffect.BoostHp(effect.value)
			"antipoison" -> PotionEffect.Antipoison(effect.value)
			else -> PotionEffect.Unsupported(effect.code)
		}
	}
}
