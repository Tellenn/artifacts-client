package com.tellenn.artifacts.api.model.action

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.CooledAction
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.map.GameMap
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** DestinationSchema — where to move a character to. */
@Serializable
data class MoveRequest(
	val x: Int,
	val y: Int,
	@SerialName("map_id") val mapId: Int? = null,
)

/** CharacterMovementDataSchema — result of a move action. */
@Serializable
data class MoveActionData(
	override val cooldown: Cooldown,
	val destination: GameMap,
	/** Path taken from start to destination, as [x, y] coordinate pairs. */
	val path: List<List<Int>>,
	val character: Character,
) : CooledAction
