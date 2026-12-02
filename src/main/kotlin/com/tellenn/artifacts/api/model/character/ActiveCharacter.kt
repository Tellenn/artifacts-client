package com.tellenn.artifacts.api.model.character

import com.tellenn.artifacts.api.model.shared.MapLayer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** ActiveCharacterSchema — the public snapshot of a currently active character. */
@Serializable
data class ActiveCharacter(
	val name: String,
	val account: String,
	val skin: String,
	val x: Int,
	val y: Int,
	val layer: MapLayer,
	@SerialName("map_id") val mapId: Int,
)
