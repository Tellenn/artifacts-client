package com.tellenn.artifacts.api.model.offering

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Today's seasonal offerings rotation (DailySeasonalOfferingsSchema). */
@Serializable
data class DailySeasonalOfferings(
	/** UTC date of this rotation. */
	val date: String,
	/** Next daily reset at midnight UTC. */
	@SerialName("expires_at") val expiresAt: String,
	/** The two skills selected for this rotation. */
	val skills: List<String>,
	/** Percentage of the current level XP requirement granted on completion. */
	@SerialName("xp_reward_percent") val xpRewardPercent: Int = 25,
	val offerings: List<SeasonalOffering> = emptyList(),
)
