package com.tellenn.artifacts.api.model.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * SimpleEffectSchema — an effect embedded on another object (a monster's
 * combat effects, an item's stat effects): code, value, description.
 *
 * Distinct from the catalog [com.tellenn.artifacts.api.model.effect.Effect],
 * which additionally carries a name, type and subtype; use
 * `Effect.fromSimpleEffect` to lift this shape into that one.
 */
@Serializable
data class SimpleEffect(
	val code: String,
	val value: Int,
	val description: String,
)

/** The 7 crafting skills. */
@Serializable
enum class CraftSkill {
	@SerialName("weaponcrafting") WEAPONCRAFTING,
	@SerialName("gearcrafting") GEARCRAFTING,
	@SerialName("jewelrycrafting") JEWELRYCRAFTING,
	@SerialName("cooking") COOKING,
	@SerialName("woodcutting") WOODCUTTING,
	@SerialName("mining") MINING,
	@SerialName("alchemy") ALCHEMY,
}

/** The gathering skills. */
@Serializable
enum class GatheringSkill {
	@SerialName("mining") MINING,
	@SerialName("woodcutting") WOODCUTTING,
	@SerialName("fishing") FISHING,
	@SerialName("alchemy") ALCHEMY,
}
