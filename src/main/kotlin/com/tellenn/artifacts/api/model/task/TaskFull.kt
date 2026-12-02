package com.tellenn.artifacts.api.model.task

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Skill — a gathering or crafting skill used by tasks. */
@Serializable
enum class Skill {
	@SerialName("weaponcrafting") WEAPONCRAFTING,
	@SerialName("gearcrafting") GEARCRAFTING,
	@SerialName("jewelrycrafting") JEWELRYCRAFTING,
	@SerialName("cooking") COOKING,
	@SerialName("woodcutting") WOODCUTTING,
	@SerialName("mining") MINING,
	@SerialName("alchemy") ALCHEMY,
	@SerialName("fishing") FISHING,
}

/** TaskFullSchema — a task catalog entry with level and quantity ranges. */
@Serializable
data class TaskFull(
	val code: String,
	val level: Int,
	val type: TaskType,
	@SerialName("min_quantity") val minQuantity: Int,
	@SerialName("max_quantity") val maxQuantity: Int,
	val skill: String? = null,
	val rewards: Rewards,
)
