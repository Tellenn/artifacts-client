package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item

/**
 * How swapping gear changes a character snapshot. The game aggregates every
 * equipped item's effects into the character's stats, so simulating a loadout
 * that differs from the live one is taking the worn items' effects off and
 * applying the new items' effects.
 */
object GearEffects {

	/**
	 * [base]'s stats with [removed] gear effects taken off and [added] applied.
	 * Stat effects (attacks, damage bonuses, resistances, HP pool, haste,
	 * crit, wisdom, initiative, threat, prospecting, speed) are modeled;
	 * unknown effect codes are ignored. Lists are per equipped slot, so the
	 * same item worn twice counts twice.
	 */
	fun withGear(base: Character, removed: List<Item>, added: List<Item>): Character {
		val deltas = mutableMapOf<String, Int>()
		removed.forEach { it.effects.forEach { effect -> deltas.merge(effect.code, -effect.value, Int::plus) } }
		added.forEach { it.effects.forEach { effect -> deltas.merge(effect.code, effect.value, Int::plus) } }

		fun delta(code: String): Int = deltas[code] ?: 0
		return base.copy(
			attackFire = base.attackFire + delta("attack_fire"),
			attackEarth = base.attackEarth + delta("attack_earth"),
			attackWater = base.attackWater + delta("attack_water"),
			attackAir = base.attackAir + delta("attack_air"),
			dmg = base.dmg + delta("dmg"),
			dmgFire = base.dmgFire + delta("dmg_fire"),
			dmgEarth = base.dmgEarth + delta("dmg_earth"),
			dmgWater = base.dmgWater + delta("dmg_water"),
			dmgAir = base.dmgAir + delta("dmg_air"),
			resFire = base.resFire + delta("res_fire"),
			resEarth = base.resEarth + delta("res_earth"),
			resWater = base.resWater + delta("res_water"),
			resAir = base.resAir + delta("res_air"),
			maxHp = base.maxHp + delta("hp"),
			haste = base.haste + delta("haste"),
			criticalStrike = base.criticalStrike + delta("critical_strike"),
			wisdom = base.wisdom + delta("wisdom"),
			initiative = base.initiative + delta("initiative"),
			threat = base.threat + delta("threat"),
			prospecting = base.prospecting + delta("prospecting"),
			speed = base.speed + delta("speed"),
		)
	}
}
