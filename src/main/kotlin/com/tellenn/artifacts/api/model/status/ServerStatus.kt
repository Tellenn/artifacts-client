package com.tellenn.artifacts.api.model.status

import com.tellenn.artifacts.api.model.shared.RewardType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** RateLimitSchema — one server-advertised rate limit. */
@Serializable
data class RateLimit(
	val type: String,
	val value: String,
)

/** StatusSeasonRewardSchema — a season reward shown in server details. */
@Serializable
data class StatusSeasonReward(
	val code: String,
	val type: RewardType,
	val description: String,
	@SerialName("required_points") val requiredPoints: Int,
	val quantity: Int = 1,
	@SerialName("member_required") val memberRequired: Boolean = false,
	@SerialName("first_only") val firstOnly: Boolean = false,
)

/** SeasonSchema — current season details. */
@Serializable
data class Season(
	val name: String? = null,
	val number: Int? = null,
	@SerialName("start_date") val startDate: String? = null,
	val rewards: List<StatusSeasonReward>,
)

/** ServerStatus — game server details (StatusSchema). */
@Serializable
data class ServerStatus(
	val version: String,
	@SerialName("server_time") val serverTime: String,
	@SerialName("max_level") val maxLevel: Int,
	@SerialName("max_skill_level") val maxSkillLevel: Int,
	@SerialName("characters_online") val charactersOnline: Int,
	val season: Season? = null,
	@SerialName("rate_limits") val rateLimits: List<RateLimit>,
)

/** TokenResponseSchema — a newly generated API token. */
@Serializable
data class TokenResponse(
	val token: String,
)
