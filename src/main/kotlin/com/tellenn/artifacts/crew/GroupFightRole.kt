package com.tellenn.artifacts.crew

/**
 * A crew member's job in a **group fight** (boss rendezvous, raid) — our
 * doctrine, not the game's. The team splits so the monster's targeting rule
 * works for it instead of against it: the monster strikes the
 * **highest-threat** character 90% of the time, so one member stacks threat
 * and defenses and takes the hits, while the others stack attack and deal
 * the damage the fight is gated on.
 *
 * - **TANK** — resistance, HP and threat
 *   ([com.tellenn.artifacts.services.GearScoring.tankAgainst]), plus a
 *   protection rune (`shell`, `guard`): the one the boss looks at.
 * - **STRIKER** — attack ([com.tellenn.artifacts.services.GearScoring.combatAgainst]),
 *   plus an offensive rune (`burn`, `lifesteal`, `vampiric_strike`, …).
 *
 * [runeKeywords] are the rune effect codes the role fights for (summed at
 * face value by [com.tellenn.artifacts.services.GearScoring.rune]): a rune
 * carries combat keywords, not stat effects, so the keywords are the whole
 * quality of a rune for its wearer. Sustain keywords (`healing`,
 * `healing_aura`) count for both — a dead striker deals no damage, and an
 * aura never heals its own bearer, so on a striker it is pure team value.
 */
enum class GroupFightRole(val runeKeywords: Set<String>) {
	TANK(setOf("shell", "guard", "healing", "healing_aura")),
	STRIKER(setOf("burn", "lifesteal", "vampiric_strike", "frenzy", "greed", "enchanted_mirror", "healing", "healing_aura")),
}