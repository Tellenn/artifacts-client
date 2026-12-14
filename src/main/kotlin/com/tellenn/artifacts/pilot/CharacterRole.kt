package com.tellenn.artifacts.pilot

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
