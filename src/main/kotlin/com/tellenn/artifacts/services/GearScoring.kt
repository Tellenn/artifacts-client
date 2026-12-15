package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster

/**
 * Effect-based gear scores, shared by the gear planner (roadmap #3) and
 * equip-for-task (#8): an item's stats ARE its effects in this game, so an
 * item's quality for a wearer is the sum of the effects that wearer cares
 * about.
 */
object GearScoring {

	/** The stat effect codes combat gear is scored on. */
	val COMBAT_EFFECTS = setOf(
		"attack_fire", "attack_earth", "attack_water", "attack_air",
		"dmg", "dmg_fire", "dmg_earth", "dmg_water", "dmg_air",
		"res_fire", "res_earth", "res_water", "res_air",
		"hp", "haste", "critical_strike",
	)

	/** An item's total wisdom. */
	fun wisdom(item: Item): Int =
		item.effects.filter { it.code == "wisdom" }.sumOf { it.value }

	/** A rough total of the item's combat stats. */
	fun combat(item: Item): Int =
		item.effects.filter { it.code in COMBAT_EFFECTS }.sumOf { it.value }

	/**
	 * An item's combat value **against [monster]**: damaging effects count
	 * for the damage they actually land, i.e. scaled by the monster's
	 * resistance to their element (a negative resistance is a bonus), while
	 * defensive and utility effects keep their face value.
	 */
	fun combatAgainst(item: Item, monster: Monster): Int =
		item.effects.filter { it.code in COMBAT_EFFECTS }.sumOf { effect ->
			val element = effect.code.substringAfterLast('_')
			val damaging = effect.code.startsWith("attack_") || effect.code.startsWith("dmg_")
			val resistance = if (damaging && element in ELEMENTS) monster.resistance(element) else 0
			effect.value * (100 - resistance).coerceAtLeast(0) / 100
		}

	private val ELEMENTS = setOf("fire", "earth", "water", "air")

	private fun Monster.resistance(element: String): Int = when (element) {
		"fire" -> resFire
		"earth" -> resEarth
		"water" -> resWater
		"air" -> resAir
		else -> 0
	}
}
