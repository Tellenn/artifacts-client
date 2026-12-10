package com.tellenn.artifacts.api.model.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** RewardType — the type of a season reward (used by season rewards and server status). */
@Serializable
enum class RewardType {
	@SerialName("badge") BADGE,
	@SerialName("skin") SKIN,
	@SerialName("gold") GOLD,
	@SerialName("item") ITEM,
}
