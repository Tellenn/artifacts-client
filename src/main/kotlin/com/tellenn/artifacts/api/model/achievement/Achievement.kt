package com.tellenn.artifacts.api.model.achievement

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** AchievementType — the activity tracked by an achievement objective. */
@Serializable
enum class AchievementType {
	@SerialName("combat_kill") COMBAT_KILL,
	@SerialName("combat_drop") COMBAT_DROP,
	@SerialName("combat_level") COMBAT_LEVEL,
	@SerialName("gathering") GATHERING,
	@SerialName("crafting") CRAFTING,
	@SerialName("recycling") RECYCLING,
	@SerialName("task") TASK,
	@SerialName("favor") FAVOR,
	@SerialName("other") OTHER,
	@SerialName("use") USE,
	@SerialName("npc_buy") NPC_BUY,
	@SerialName("npc_sell") NPC_SELL,
}

/** RewardItemSchema — a single item reward. */
@Serializable
data class RewardItem(
	val code: String,
	val quantity: Int,
)

/** AchievementObjectiveSchema — one objective in an achievement. */
@Serializable
data class AchievementObjective(
	val type: AchievementType,
	val target: String? = null,
	val total: Int,
)

/** AchievementRewardsSchema — gold and item rewards for an achievement. */
@Serializable
data class AchievementRewards(
	val gold: Int = 0,
	val items: List<RewardItem>? = null,
)

/** AchievementSchema — an achievement definition. */
@Serializable
data class Achievement(
	val name: String,
	val code: String,
	val description: String,
	val points: Int,
	val objectives: List<AchievementObjective>,
	val rewards: AchievementRewards,
)

/** AccountAchievementObjectiveSchema — an achievement objective with account progress. */
@Serializable
data class AccountAchievementObjective(
	val type: AchievementType,
	val target: String? = null,
	val progress: Int = 0,
	val total: Int,
)

/** AccountAchievementSchema — full achievement data with account progress. */
@Serializable
data class AccountAchievement(
	val name: String,
	val code: String,
	val description: String,
	val points: Int,
	val objectives: List<AccountAchievementObjective>,
	val rewards: AchievementRewards,
	@SerialName("completed_at") val completedAt: String? = null,
)
