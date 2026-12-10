package com.tellenn.artifacts.api.model.event

import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.map.MapTransition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** EventContentSchema — content spawned by an event. */
@Serializable
data class EventContent(
	val type: MapContentType,
	val code: String,
)

/** EventMapSchema — a map affected by an event. */
@Serializable
data class EventMap(
	@SerialName("map_id") val mapId: Int,
	val x: Int,
	val y: Int,
	val layer: String,
	val skin: String,
)

/** EventSchema — a game event definition. */
@Serializable
data class Event(
	val name: String,
	val code: String,
	val content: EventContent? = null,
	val maps: List<EventMap>,
	val duration: Int,
	val rate: Int,
	val cooldown: Int = 0,
	@SerialName("cooldown_expiration") val cooldownExpiration: String? = null,
	val price: Int? = null,
	val transition: MapTransition? = null,
)

/** ActiveEventSchema — an event currently active on a map. */
@Serializable
data class ActiveEvent(
	val name: String,
	val code: String,
	val map: GameMap,
	@SerialName("previous_map") val previousMap: GameMap,
	val duration: Int,
	val expiration: String,
	@SerialName("created_at") val createdAt: String,
)
