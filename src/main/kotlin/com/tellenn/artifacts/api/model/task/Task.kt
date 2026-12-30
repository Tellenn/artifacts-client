package com.tellenn.artifacts.api.model.task

import com.tellenn.artifacts.api.model.shared.SimpleItem
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Task objective types. */
@Serializable
enum class TaskType {
	@SerialName("monsters") MONSTERS,
	@SerialName("items") ITEMS,
}

/** Rewards for completing a task (or drawn by a task-master exchange). */
@Serializable
data class Rewards(
	val items: List<SimpleItem> = emptyList(),
	val gold: Int = 0,
)

/** A task objective and its rewards (TaskSchema). */
@Serializable
data class Task(
	val code: String,
	val type: TaskType,
	val total: Int,
	val rewards: Rewards,
)
