package com.tellenn.artifacts.api.model.season

import com.tellenn.artifacts.api.model.shared.RewardType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** SeasonRewardSchema — a reward earned through season achievement points. */
@Serializable
data class SeasonReward(
	val code: String,
	val type: RewardType,
	val description: String,
	@SerialName("required_points") val requiredPoints: Int,
	val quantity: Int = 1,
	@SerialName("member_required") val memberRequired: Boolean = false,
	@SerialName("first_only") val firstOnly: Boolean = false,
)
