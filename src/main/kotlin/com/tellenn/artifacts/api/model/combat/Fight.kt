package com.tellenn.artifacts.api.model.combat

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CooledAction
import com.tellenn.artifacts.api.model.shared.Drop
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Outcome of a fight (FightResult). */
@Serializable
enum class FightResult {
	@SerialName("win") WIN,
	@SerialName("loss") LOSS,
}

/** CharacterMultiFightResultSchema — results for one participant in combat. */
@Serializable
data class CharacterMultiFightResult(
	/** "Name of the character." */
	@SerialName("character_name") val characterName: String,
	/** "XP gained by this character." */
	val xp: Int,
	/** "Gold gained by this character." */
	val gold: Int,
	/** "Items dropped for this character." */
	val drops: List<Drop>,
	/** "Character's HP at the end of combat." */
	@SerialName("final_hp") val finalHp: Int,
)

/** CharacterFightSchema — combat turns, logs and per-character results. */
@Serializable
data class CharacterFight(
	/** "The result of the fight." */
	val result: FightResult,
	/** "Numbers of the turns of the combat." */
	val turns: Int,
	/** "The code of the monster fought." */
	val opponent: String,
	/** "The fight logs." */
	val logs: List<String>,
	/** "Results for each character." */
	val characters: List<CharacterMultiFightResult>,
)

/** CharacterFightDataSchema — result of a fight action. */
@Serializable
data class FightActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Character fight details." */
	val fight: CharacterFight,
	/** "All characters involved." */
	val characters: List<Character>,
) : CooledAction
