package com.tellenn.artifacts.api.model.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Map layers of the Artifacts world — used by maps, character positions and transitions. */
@Serializable
enum class MapLayer {
	@SerialName("interior") INTERIOR,
	@SerialName("overworld") OVERWORLD,
	@SerialName("underground") UNDERGROUND,
}
