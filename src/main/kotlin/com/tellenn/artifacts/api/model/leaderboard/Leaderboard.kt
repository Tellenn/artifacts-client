package com.tellenn.artifacts.api.model.leaderboard

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** CharacterLeaderboardType — a character leaderboard sort key. */
@Serializable
enum class CharacterLeaderboardType {
	@SerialName("combat") COMBAT,
	@SerialName("woodcutting") WOODCUTTING,
	@SerialName("mining") MINING,
	@SerialName("fishing") FISHING,
	@SerialName("weaponcrafting") WEAPONCRAFTING,
	@SerialName("gearcrafting") GEARCRAFTING,
	@SerialName("jewelrycrafting") JEWELRYCRAFTING,
	@SerialName("cooking") COOKING,
	@SerialName("alchemy") ALCHEMY,
}

/** AccountLeaderboardType — an account leaderboard sort key. */
@Serializable
enum class AccountLeaderboardType {
	@SerialName("achievements_points") ACHIEVEMENTS_POINTS,
	@SerialName("gold") GOLD,
}

/** CharacterLeaderboardSchema — one character leaderboard entry. */
@Serializable
data class CharacterLeaderboard(
	val position: Int,
	val name: String,
	val account: String,
	val member: Boolean,
	val skin: String,
	val level: Int,
	@SerialName("total_xp") val totalXp: Int,
	@SerialName("mining_level") val miningLevel: Int,
	@SerialName("mining_total_xp") val miningTotalXp: Int,
	@SerialName("woodcutting_level") val woodcuttingLevel: Int,
	@SerialName("woodcutting_total_xp") val woodcuttingTotalXp: Int,
	@SerialName("fishing_level") val fishingLevel: Int,
	@SerialName("fishing_total_xp") val fishingTotalXp: Int,
	@SerialName("weaponcrafting_level") val weaponcraftingLevel: Int,
	@SerialName("weaponcrafting_total_xp") val weaponcraftingTotalXp: Int,
	@SerialName("gearcrafting_level") val gearcraftingLevel: Int,
	@SerialName("gearcrafting_total_xp") val gearcraftingTotalXp: Int,
	@SerialName("jewelrycrafting_level") val jewelrycraftingLevel: Int,
	@SerialName("jewelrycrafting_total_xp") val jewelrycraftingTotalXp: Int,
	@SerialName("cooking_level") val cookingLevel: Int,
	@SerialName("cooking_total_xp") val cookingTotalXp: Int,
	@SerialName("alchemy_level") val alchemyLevel: Int,
	@SerialName("alchemy_total_xp") val alchemyTotalXp: Int,
	val gold: Int,
)

/** AccountLeaderboardSchema — one account leaderboard entry. */
@Serializable
data class AccountLeaderboard(
	val position: Int,
	val account: String,
	val member: Boolean,
	@SerialName("achievements_points") val achievementsPoints: Int,
	@SerialName("completed_at") val completedAt: String? = null,
	val gold: Int,
)
