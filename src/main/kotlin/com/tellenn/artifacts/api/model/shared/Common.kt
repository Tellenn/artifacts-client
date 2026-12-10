package com.tellenn.artifacts.api.model.shared

import com.tellenn.artifacts.api.model.shared.ActionType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * CooldownSchema — the pacing gate returned by every action. The per-character
 * timegate consumes this before allowing the next action.
 *
 * Timestamps are kept as the raw ISO-8601 strings from the server; use the
 * computed instant properties for date math.
 */
@Serializable
data class Cooldown(
	@SerialName("total_seconds") val totalSeconds: Int,
	@SerialName("remaining_seconds") val remainingSeconds: Int,
	@SerialName("started_at") val startedAt: String,
	@SerialName("expiration") val expiration: String,
	val reason: ActionType? = null,
) {
	val startedAtInstant: Instant get() = Instant.parse(startedAt)
	val expirationInstant: Instant get() = Instant.parse(expiration)
}

/** The action type that triggered a cooldown. */
@Serializable
enum class ActionType {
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
	@SerialName("task") TASK,
	@SerialName("recycling") RECYCLING,
	@SerialName("rest") REST,
	@SerialName("use") USE,
	@SerialName("buy_bank_expansion") BUY_BANK_EXPANSION,
	@SerialName("give_item") GIVE_ITEM,
	@SerialName("give_gold") GIVE_GOLD,
	@SerialName("raid_deposit") RAID_DEPOSIT,
	@SerialName("change_skin") CHANGE_SKIN,
	@SerialName("rename") RENAME,
	@SerialName("transition") TRANSITION,
	@SerialName("claim_item") CLAIM_ITEM,
	@SerialName("offering") OFFERING,
	@SerialName("sandbox_give_gold") SANDBOX_GIVE_GOLD,
	@SerialName("sandbox_give_item") SANDBOX_GIVE_ITEM,
	@SerialName("sandbox_give_xp") SANDBOX_GIVE_XP,
	@SerialName("sandbox_clear_cooldown") SANDBOX_CLEAR_COOLDOWN,
	@SerialName("sandbox_teleport") SANDBOX_TELEPORT,
}

/**
 * Implemented by every action result payload. The per-character timegate reads
 * [cooldown] to pace the character's next action.
 */
interface CooledAction {
	val cooldown: Cooldown
}

/** A requirement attached to a map access, item usage or transition. */
@Serializable
data class Condition(
	val code: String,
	val operator: ConditionOperator,
	val value: Int,
)

/** Condition operators used by map access, item usage and transitions. */
@Serializable
enum class ConditionOperator {
	@SerialName("eq") EQ,
	@SerialName("ne") NE,
	@SerialName("gt") GT,
	@SerialName("lt") LT,
	@SerialName("cost") COST,
	@SerialName("has_item") HAS_ITEM,
	@SerialName("achievement_unlocked") ACHIEVEMENT_UNLOCKED,
}

/** A paged result from a documentation endpoint. */
@Serializable
data class DataPage<T>(
	val data: List<T>,
	val total: Int,
	val page: Int,
	val size: Int,
	val pages: Int,
)

/** SimpleItemSchema — an item referenced by code and quantity (craft materials, bank, drops…). */
@Serializable
data class SimpleItem(
	val code: String,
	val quantity: Int,
)

/** An inventory slot on a character. The API lists every slot; empty ones carry a blank code. */
@Serializable
data class InventorySlot(
	val slot: Int,
	val code: String,
	val quantity: Int,
) {
	/** True when the slot actually holds an item (empty slots are listed with a blank code). */
	val isOccupied: Boolean get() = code.isNotBlank() && quantity > 0
}

/** An effect currently stored on a character (active effect, value). */
@Serializable
data class StorageEffect(
	val code: String,
	val value: Int,
)

/** Items received from a gathering/crafting action (SkillInfoSchema). */
@Serializable
data class SkillDetails(
	val xp: Int,
	val items: List<Drop>,
)

/** An item quantity gained or consumed by an action (DropSchema). */
@Serializable
data class Drop(
	val code: String,
	val quantity: Int,
)
