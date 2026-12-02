package com.tellenn.artifacts.api.model.offering

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** OfferingCategory — combat or skill category for a seasonal offering. */
@Serializable
enum class OfferingCategory {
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

/** SelectedOfferingStatus — progress status of a selected offering. */
@Serializable
enum class SelectedOfferingStatus {
	@SerialName("accepted") ACCEPTED,
	@SerialName("completed") COMPLETED,
}

/** SelectedOfferingSchema — an offering accepted or completed by a character today. */
@Serializable
data class SelectedOffering(
	@SerialName("offering_id") val offeringId: String,
	val category: OfferingCategory,
	val status: SelectedOfferingStatus,
	@SerialName("accepted_at") val acceptedAt: String,
	@SerialName("completed_at") val completedAt: String? = null,
	@SerialName("reward_xp") val rewardXp: Int = 0,
	val requirement: OfferingRequirement,
	val favor: OfferingFavor,
	@SerialName("expires_at") val expiresAt: String,
)

/** CharacterSeasonalOfferingsSchema — the daily offering rotation for a character. */
@Serializable
data class CharacterSeasonalOfferings(
	val date: String,
	@SerialName("expires_at") val expiresAt: String,
	val skills: List<String>,
	@SerialName("xp_reward_percent") val xpRewardPercent: Int = 25,
	val offerings: List<SeasonalOffering>,
	@SerialName("selected_offerings") val selectedOfferings: List<SelectedOffering>,
	@SerialName("completed_categories") val completedCategories: List<String>,
	@SerialName("active_favors") val activeFavors: List<OfferingFavor>,
)
