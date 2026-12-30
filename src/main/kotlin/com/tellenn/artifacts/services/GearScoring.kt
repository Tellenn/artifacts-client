package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.crew.GroupFightRole
import kotlin.math.roundToInt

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

	/** The stat effect codes the tank's kit is scored on. */
	val TANK_EFFECTS = setOf("res_fire", "res_earth", "res_water", "res_air", "hp", "threat")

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
	 *
	 * Critical strike is a **chance** for a ×1.5 hit, so it multiplies the
	 * damage already landed (`damage × (1 + crit/200)`) instead of adding its
	 * percentage as if it were damage: 1 point of crit is worth a fraction of
	 * a damage point, not one.
	 */
	fun combatAgainst(item: Item, monster: Monster): Int {
		var damage = 0
		var crit = 0
		var flat = 0
		item.effects.filter { it.code in COMBAT_EFFECTS }.forEach { effect ->
			when {
				effect.code == "critical_strike" -> crit += effect.value
				effect.code.startsWith("attack_") || effect.code.startsWith("dmg_") -> {
					val element = effect.code.substringAfterLast('_')
					val resistance = if (element in ELEMENTS) monster.resistance(element) else 0
					damage += effect.value * (100 - resistance).coerceAtLeast(0) / 100
				}
				else -> flat += effect.value
			}
		}
		val expectedCritMultiplier = 1.0 + crit * 0.5 / 100.0
		return (damage * expectedCritMultiplier).roundToInt() + flat
	}

	/**
	 * An item's tank value **against [monster]** (the group-fight doctrine,
	 * [GroupFightRole.TANK]): HP and threat count at face value, each
	 * resistance for the share of the monster's attack carried by its
	 * element — a resistance to an element the monster never strikes with is
	 * dead weight, and the element carrying most of its damage is the one
	 * worth resisting. Threat is deliberate: the monster targets the
	 * highest-threat character 90% of the time, so the tank's job is to be
	 * the one the boss looks at, not the strikers.
	 *
	 * A monster that attacks with nothing makes every resistance worthless:
	 * only HP and threat then count.
	 */
	fun tankAgainst(item: Item, monster: Monster): Int {
		val totalAttack = monster.attackFire + monster.attackEarth + monster.attackWater + monster.attackAir
		return item.effects.filter { it.code in TANK_EFFECTS }.sumOf { effect ->
			when (effect.code) {
				"res_fire" -> if (totalAttack > 0) effect.value * monster.attackFire / totalAttack else 0
				"res_earth" -> if (totalAttack > 0) effect.value * monster.attackEarth / totalAttack else 0
				"res_water" -> if (totalAttack > 0) effect.value * monster.attackWater / totalAttack else 0
				"res_air" -> if (totalAttack > 0) effect.value * monster.attackAir / totalAttack else 0
				else -> effect.value
			}
		}
	}

	/**
	 * A rune's value for [role] in a group fight: the sum of the combat
	 * keywords that role fights for ([GroupFightRole.runeKeywords]), at face
	 * value. Stat effects are not counted — the rune catalog carries combat
	 * keywords only, so the keywords are the whole quality of a rune for its
	 * wearer.
	 */
	fun rune(item: Item, role: GroupFightRole): Int =
		item.effects.filter { it.code in role.runeKeywords }.sumOf { it.value }

	private val ELEMENTS = setOf("fire", "earth", "water", "air")

	private fun Monster.resistance(element: String): Int = when (element) {
		"fire" -> resFire
		"earth" -> resEarth
		"water" -> resWater
		"air" -> resAir
		else -> 0
	}
}
