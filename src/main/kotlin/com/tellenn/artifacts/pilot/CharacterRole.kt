package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.services.GroupFightRole

/**
 * A pilot role — our own concept, not an in-game one. It is what guides what a
 * character does: a character's control loop (its "thread" in the
 * [com.tellenn.artifacts.engine.CharacterManager]) takes the role of its
 * character and runs the activity that role describes.
 *
 * Each role is expected to map 1:1 to a **job** — a definition file that
 * describes the loop's activity (which skill to train, where, with what
 * fallbacks). Jobs are introduced with the character engine; the role is the
 * stable key wired into the roster today.
 */
enum class CharacterRole(val label: String) {
	/** Kepo — woodcutting gathering, feeding wood to crafters. */
	WOODWORKER("Bûcheron"),
	/** Renoir — crafting at workshops (gear, weapons). */
	CRAFTER("Artisan"),
	/** Cloud — combat progression; first in line for group-up boss fights. */
	FIGHTER("Combattant"),
	/** Aerith — alchemy and cooking; keeps the others stocked with consumables. */
	ALCHEMIST_COOK("Alchimiste"),
	/** Tellenn — mining gathering, feeding ore to crafters. */
	MINER("Mineur"),
}

/**
 * How much this role prefers a kind of work-pool chunk: 0 is its specialty,
 * higher is less preferred. A claim sorts by this rank and then falls back to
 * any chunk the character can serve, so it is a priority, never a
 * restriction. [skill] is the gathering skill of the chunk's item, null for
 * combat work (a monster drop nobody gathers).
 */
fun CharacterRole.affinity(skill: GatheringSkill?): Int = when (this) {
	CharacterRole.MINER -> if (skill == GatheringSkill.MINING) 0 else 1
	CharacterRole.WOODWORKER -> if (skill == GatheringSkill.WOODCUTTING) 0 else 1
	CharacterRole.ALCHEMIST_COOK -> when (skill) {
		GatheringSkill.ALCHEMY -> 0
		GatheringSkill.FISHING -> 1
		else -> 2
	}
	CharacterRole.FIGHTER, CharacterRole.CRAFTER -> if (skill == null) 0 else 1
}

/**
 * This role's job in a **group fight** (boss rendezvous, raid) — the crew's
 * doctrine, not the game's: the fighter leads and **tanks** (resistances,
 * HP, threat, the protection rune — the monster strikes the highest-threat
 * character 90% of the time, so it is the one the boss must look at), every
 * other role **strikes** (attack gear, offensive rune). See
 * [com.tellenn.artifacts.services.GroupFightRole] and
 * `TaskGearService.equipGroupFightGear`.
 */
fun CharacterRole.groupFightRole(): GroupFightRole = when (this) {
	CharacterRole.FIGHTER -> GroupFightRole.TANK
	else -> GroupFightRole.STRIKER
}

/**
 * A named crew member's group-fight job; a name outside the roster strikes —
 * attack is the default combat behavior, tanking is a deliberate doctrine.
 */
fun groupFightRoleOf(name: String): GroupFightRole =
	CharacterRoster.byName(name)?.role?.groupFightRole() ?: GroupFightRole.STRIKER
