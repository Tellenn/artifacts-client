package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.shared.StorageEffect

/**
 * One combat keyword granted by a character's equipment (runes), decoded from
 * the character snapshot's `effects`. Semantics pinned from the `/effects`
 * catalog and the official `simulation/fight` logs.
 */
sealed interface HeroEffect {
	/**
	 * Below 40% of their HP, the bearer gains {value}% resistance to all
	 * elements for 3 of their turns. Once per combat, boss/raid fights only
	 * (upstream: "This effect is only active during boss or raid boss fights").
	 */
	data class Shell(val percentResistance: Int) : HeroEffect

	/**
	 * Every 2 played turns, heals all allies for {value}% of their max HP.
	 * Never heals the bearer (upstream: "This effect does not heal the caster").
	 */
	data class HealingAura(val percentOfMaxHp: Int) : HeroEffect

	/**
	 * While any ally is below 50% HP, at the start of the bearer's turn protects
	 * the lowest-HP ally, redirecting {value}% of its damage to the bearer until
	 * the bearer's next turn. At most 3 activations per combat.
	 */
	data class Guard(val percentRedirected: Int) : HeroEffect

	/**
	 * After landing a critical hit, heals the lowest-HP ally for {value}% of the
	 * HP damage dealt that turn. At most once every 3 turns; never the bearer.
	 */
	data class VampiricStrike(val percentOfDamage: Int) : HeroEffect

	companion object {
		/** The combat keyword in [effect], or null for ordinary stat effects. */
		fun from(effect: StorageEffect): HeroEffect? = when (effect.code) {
			"shell" -> Shell(effect.value)
			"healing_aura" -> HealingAura(effect.value)
			"guard" -> Guard(effect.value)
			"vampiric_strike" -> VampiricStrike(effect.value)
			else -> null
		}
	}
}
