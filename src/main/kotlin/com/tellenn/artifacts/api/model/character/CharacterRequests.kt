package com.tellenn.artifacts.api.model.character

import kotlinx.serialization.Serializable

/** AddCharacterSchema — the name and skin for a new character. */
@Serializable
data class AddCharacter(
	val name: String,
	val skin: String,
)

/** DeleteCharacterSchema — the name of the character to delete. */
@Serializable
data class DeleteCharacter(
	val name: String,
)
