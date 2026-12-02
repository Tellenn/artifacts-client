package com.tellenn.artifacts.api.model.offering

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The item an offering requires. */
@Serializable
data class OfferingRequirement(
	val code: String,
	val quantity: Int,
)

/** The XP/drop favor granted after completing an offering. */
@Serializable
data class OfferingFavor(
	/** "monster", "resource" or "craft". */
	@SerialName("target_type") val targetType: String,
	@SerialName("target_code") val targetCode: String,
	@SerialName("xp_multiplier") val xpMultiplier: Double = 1.5,
	@SerialName("drop_multiplier") val dropMultiplier: Double = 1.0,
)

/** A daily seasonal offering (SeasonalOfferingSchema). */
@Serializable
data class SeasonalOffering(
	val id: String,
	/** Combat or a skill category. */
	val category: String,
	/** "monster", "resource" or "craft". */
	val type: String,
	@SerialName("level_min") val levelMin: Int,
	@SerialName("level_max") val levelMax: Int,
	val requirement: OfferingRequirement,
	val favor: OfferingFavor,
)
