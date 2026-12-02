package com.tellenn.artifacts.api.model.offering

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Skill or combat category rewarded by an offering (OfferingRewardSchema.category). */
@Serializable
enum class OfferingRewardCategory {
	@SerialName("combat") COMBAT,
	@SerialName("mining") MINING,
	@SerialName("woodcutting") WOODCUTTING,
	@SerialName("fishing") FISHING,
	@SerialName("alchemy") ALCHEMY,
	@SerialName("weaponcrafting") WEAPONCRAFTING,
	@SerialName("gearcrafting") GEARCRAFTING,
	@SerialName("jewelrycrafting") JEWELRYCRAFTING,
	@SerialName("cooking") COOKING,
}

/** OfferingRewardSchema — immediate reward granted by a completed offering. */
@Serializable
data class OfferingReward(
	val category: OfferingRewardCategory,
	/** "XP granted immediately." */
	val xp: Int,
)
