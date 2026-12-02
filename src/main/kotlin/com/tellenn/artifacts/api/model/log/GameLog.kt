package com.tellenn.artifacts.api.model.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** LogType — the action recorded by a game log entry. */
@Serializable
enum class LogType {
	@SerialName("spawn") SPAWN,
	@SerialName("delete_character") DELETE_CHARACTER,
	@SerialName("movement") MOVEMENT,
	@SerialName("fight") FIGHT,
	@SerialName("raid_fight") RAID_FIGHT,
	@SerialName("multi_fight") MULTI_FIGHT,
	@SerialName("crafting") CRAFTING,
	@SerialName("gathering") GATHERING,
	@SerialName("buy_ge") BUY_GE,
	@SerialName("sell_ge") SELL_GE,
	@SerialName("create_buy_order_ge") CREATE_BUY_ORDER_GE,
	@SerialName("fill_buy_order_ge") FILL_BUY_ORDER_GE,
	@SerialName("buy_npc") BUY_NPC,
	@SerialName("sell_npc") SELL_NPC,
	@SerialName("cancel_ge") CANCEL_GE,
	@SerialName("delete_item") DELETE_ITEM,
	@SerialName("deposit_item") DEPOSIT_ITEM,
	@SerialName("withdraw_item") WITHDRAW_ITEM,
	@SerialName("deposit_gold") DEPOSIT_GOLD,
	@SerialName("withdraw_gold") WITHDRAW_GOLD,
	@SerialName("equip") EQUIP,
	@SerialName("unequip") UNEQUIP,
	@SerialName("new_task") NEW_TASK,
	@SerialName("task_exchange") TASK_EXCHANGE,
	@SerialName("task_cancelled") TASK_CANCELLED,
	@SerialName("task_completed") TASK_COMPLETED,
	@SerialName("task_trade") TASK_TRADE,
	@SerialName("recycling") RECYCLING,
	@SerialName("rest") REST,
	@SerialName("use") USE,
	@SerialName("buy_bank_expansion") BUY_BANK_EXPANSION,
	@SerialName("achievement") ACHIEVEMENT,
	@SerialName("give_item") GIVE_ITEM,
	@SerialName("give_gold") GIVE_GOLD,
	@SerialName("receive_item") RECEIVE_ITEM,
	@SerialName("receive_gold") RECEIVE_GOLD,
	@SerialName("raid_deposit") RAID_DEPOSIT,
	@SerialName("change_skin") CHANGE_SKIN,
	@SerialName("rename") RENAME,
	@SerialName("transition") TRANSITION,
	@SerialName("claim_item") CLAIM_ITEM,
	@SerialName("offering") OFFERING,
	@SerialName("sandbox_give_gold") SANDBOX_GIVE_GOLD,
	@SerialName("sandbox_give_item") SANDBOX_GIVE_ITEM,
	@SerialName("sandbox_give_xp") SANDBOX_GIVE_XP,
	@SerialName("sandbox_reset_account") SANDBOX_RESET_ACCOUNT,
	@SerialName("sandbox_clear_cooldown") SANDBOX_CLEAR_COOLDOWN,
	@SerialName("sandbox_teleport") SANDBOX_TELEPORT,
}

/** GameLog — one account or character action log entry (LogSchema). */
@Serializable
data class GameLog(
	val character: String,
	val account: String,
	val type: LogType,
	val description: String,
	val content: JsonObject,
	val cooldown: Int,
	@SerialName("cooldown_expiration") val cooldownExpiration: String? = null,
	@SerialName("created_at") val createdAt: String,
)
