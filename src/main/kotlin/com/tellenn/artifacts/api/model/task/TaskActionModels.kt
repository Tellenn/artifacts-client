package com.tellenn.artifacts.api.model.task

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CooledAction
import kotlinx.serialization.Serializable

/** SimpleItemSchema request shape for trading task items. */
@Serializable
data class TaskTradeRequest(
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
)

/** TaskTradeSchema — item details returned by a task trade. */
@Serializable
data class TaskTrade(
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
)

/** RewardDataSchema — result of completing or exchanging a task. */
@Serializable
data class RewardActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Reward details." */
	val rewards: Rewards,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** TaskDataSchema — result of accepting a new task. */
@Serializable
data class TaskActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Task details." */
	val task: Task,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** TaskCancelledSchema — result of cancelling a task. */
@Serializable
data class TaskCancelledActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** TaskTradeDataSchema — result of trading items with a Tasks Master. */
@Serializable
data class TaskTradeActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Reward details." */
	val trade: TaskTrade,
	/** "Player details." */
	val character: Character,
) : CooledAction
