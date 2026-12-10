package com.tellenn.artifacts.api.model.map

import com.tellenn.artifacts.api.model.shared.Condition
import com.tellenn.artifacts.api.model.shared.MapLayer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What a map tile hosts. */
@Serializable
enum class MapContentType {
	@SerialName("monster") MONSTER,
	@SerialName("resource") RESOURCE,
	@SerialName("workshop") WORKSHOP,
	@SerialName("bank") BANK,
	@SerialName("grand_exchange") GRAND_EXCHANGE,
	@SerialName("tasks_master") TASKS_MASTER,
	@SerialName("seasonal_altar") SEASONAL_ALTAR,
	@SerialName("npc") NPC,
	@SerialName("raid") RAID,
}

/** How a map tile can be accessed. */
@Serializable
enum class MapAccessType {
	@SerialName("standard") STANDARD,
	@SerialName("restricted") RESTRICTED,
	@SerialName("conditional") CONDITIONAL,
	@SerialName("blocked") BLOCKED,
}

/** The content hosted on a map tile (monster, resource, workshop, …). */
@Serializable
data class MapContent(
	val type: MapContentType,
	val code: String,
)

/** A transition from one map tile to another (e.g. entering an interior). */
@Serializable
data class MapTransition(
	@SerialName("map_id") val mapId: Int,
	val x: Int,
	val y: Int,
	val layer: MapLayer,
	val conditions: List<Condition> = emptyList(),
)

/** What a map tile offers: its content and/or a transition. */
@Serializable
data class MapInteraction(
	val content: MapContent? = null,
	val transition: MapTransition? = null,
)

/** Access rules for a map tile. */
@Serializable
data class MapAccess(
	val type: MapAccessType,
	val conditions: List<Condition> = emptyList(),
)

/** One tile of the world (MapSchema). */
@Serializable
data class GameMap(
	@SerialName("map_id") val mapId: Int,
	val name: String,
	val skin: String,
	val x: Int,
	val y: Int,
	val layer: MapLayer,
	val access: MapAccess,
	val interactions: MapInteraction = MapInteraction(),
)
