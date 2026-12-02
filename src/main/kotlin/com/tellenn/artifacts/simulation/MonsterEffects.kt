package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.shared.SimpleEffect

/**
 * One monster combat effect, decoded from the monster's `effects` array.
 * Codes and descriptions pinned from the `/effects` catalog; interpretation
 * choices (upstream leaves details open) are noted per effect.
 */
sealed interface MonsterEffect {
	/** On the bearer's first turn, burns the opponent for {value}% of the bearer's total attack (all elements). The victim takes that damage each turn, decreasing by 10% of the initial value per tick (upstream: "decreases by 10% each time"). */
	data class Burn(val percentOfTotalAttack: Int) : MonsterEffect

	/** On the bearer's first turn, poisons the opponent: they lose {value} HP at the start of each of their turns. */
	data class Poison(val damagePerTurn: Int) : MonsterEffect

	/** Every 3 played turns, the bearer restores {value}% of their max HP at the start of the turn. */
	data class Healing(val percentOfMaxHp: Int) : MonsterEffect

	/** Every {value} played turns, the bearer regains all HP (per the `/effects` catalog: "Every {value} played turns"). */
	data class Reconstitution(val everyNTurns: Int) : MonsterEffect

	/** After landing a critical strike, the bearer restores {value}% of their total attack (all elements) in HP. */
	data class Lifesteal(val percentOfTotalAttack: Int) : MonsterEffect

	/** Every 4 turns, the bearer drains {value}% of the enemy's current HP and heals themselves by the drained amount. */
	data class VoidDrain(val percentOfEnemyHp: Int) : MonsterEffect

	/** Once per combat, when the bearer drops below 25% HP, they gain {value}% damage permanently. */
	data class BerserkerRage(val percentDamage: Int) : MonsterEffect

	/** On landing a critical strike, the bearer gains {value}% damage until the end of their next turn (refreshed on further crits). */
	data class Frenzy(val percentDamage: Int) : MonsterEffect

	/** Each cumulative 10% of max HP lost grants {value}% damage for the rest of the fight. */
	data class Greed(val percentDamage: Int) : MonsterEffect

	/** At fight start and every 5 played turns, the bearer's barrier gains {value} HP; attacks hit the barrier first. */
	data class Barrier(val hp: Int) : MonsterEffect

	/** The first hit the bearer takes each turn is reduced by {value}%. */
	data class SunShield(val percentReduction: Int) : MonsterEffect

	/** When the bearer takes damage, they reflect {value}% of it back at the attacker; triggers at most once every 3 turns. */
	data class EnchantedMirror(val percentReflected: Int) : MonsterEffect

	/** After every hit the bearer takes, their resistance to that element drops by {value}% (can go negative). */
	data class Corrupted(val resistanceLossPerHit: Int) : MonsterEffect

	/** Grants {value}% resistance to a random element; re-rolled at the start of each of the bearer's turns, never repeating the previous element. */
	data class ProtectiveBubble(val percentResistance: Int) : MonsterEffect

	/** A known-but-unsimulated combat effect (multi-character or niche: `shell`, `guard`, `healing_aura`, `vampiric_strike`, `christmas_magic`, …). */
	data class NotSimulated(val code: String) : MonsterEffect

	companion object {
		fun from(effect: SimpleEffect): MonsterEffect = when (effect.code) {
			"burn" -> Burn(effect.value)
			"poison" -> Poison(effect.value)
			"healing" -> Healing(effect.value)
			"reconstitution" -> Reconstitution(effect.value)
			"lifesteal" -> Lifesteal(effect.value)
			"void_drain" -> VoidDrain(effect.value)
			"berserker_rage" -> BerserkerRage(effect.value)
			"frenzy" -> Frenzy(effect.value)
			"greed" -> Greed(effect.value)
			"barrier" -> Barrier(effect.value)
			"sun_shield" -> SunShield(effect.value)
			"enchanted_mirror" -> EnchantedMirror(effect.value)
			"corrupted" -> Corrupted(effect.value)
			"protective_bubble" -> ProtectiveBubble(effect.value)
			else -> NotSimulated(effect.code)
		}
	}
}
