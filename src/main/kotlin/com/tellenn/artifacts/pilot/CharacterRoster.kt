package com.tellenn.artifacts.pilot

/**
 * One entry of our five-character roster: the in-game identity (name, skin)
 * plus the [CharacterRole] that will drive the character's loop.
 */
data class CharacterDefinition(
	val name: String,
	val role: CharacterRole,
	/** Skin code as accepted by `POST /characters/create` (verified against `/skins`). */
	val skin: String,
)

/**
 * THE roster — the constant file of the characters we pilot.
 *
 * Names are unique across all Artifacts players; skins are one-per-character
 * and were verified to exist in the `/skins` catalog. Roles are ours alone:
 * see [CharacterRole].
 */
object CharacterRoster {

	val KEPO = CharacterDefinition(name = "Kepo", role = CharacterRole.WOODWORKER, skin = "robin_hood")
	val RENOIR = CharacterDefinition(name = "Renoir", role = CharacterRole.CRAFTER, skin = "necromancer")
	val CLOUD = CharacterDefinition(name = "Cloud", role = CharacterRole.FIGHTER, skin = "vip_founder")
	val AERITH = CharacterDefinition(name = "Aerith", role = CharacterRole.ALCHEMIST_COOK, skin = "sorcerer")
	val GUSTAVE = CharacterDefinition(name = "Gustave", role = CharacterRole.MINER, skin = "gold_founder")

	/** The full five-character crew, in deliberate order (creation order, loop start order). */
	val all: List<CharacterDefinition> = listOf(KEPO, RENOIR, CLOUD, AERITH, GUSTAVE)

	/** Roster entry by character name, case-sensitive as the game API is. */
	fun byName(name: String): CharacterDefinition? = all.firstOrNull { it.name == name }

	/** Roster entries by role (at most one per role today). */
	fun byRole(role: CharacterRole): CharacterDefinition? = all.firstOrNull { it.role == role }
}
