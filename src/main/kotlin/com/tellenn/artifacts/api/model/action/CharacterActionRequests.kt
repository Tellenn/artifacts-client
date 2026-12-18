package com.tellenn.artifacts.api.model.action

import com.tellenn.artifacts.api.model.shared.ItemSlot
import kotlinx.serialization.Serializable

/** EquipSchema — one item to move into an equipment slot. */
@Serializable
data class EquipRequest(
	/** "Item code." */
	val code: String,
	/** "Item slot." */
	val slot: ItemSlot,
	/** "Item quantity. Applicable to utilities only." */
	val quantity: Int = 1,
)

/** UnequipSchema — one item to remove from an equipment slot. */
@Serializable
data class UnequipRequest(
	/** "Item slot." */
	val slot: ItemSlot,
	/** "Item quantity. Applicable to utilities only." */
	val quantity: Int = 1,
)

/** SimpleItemSchema request shape shared by the use and delete actions. */
@Serializable
data class ItemActionRequest(
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
)

/** FightRequestSchema — "Optional list of additional character names to include in the fight (max 2 additional characters)." */
@Serializable
data class FightRequest(
	/** "Optional list of additional character names to include in the fight (max 2 additional characters)." */
	val participants: List<String> = emptyList(),
)

/** CraftingSchema — one craft to perform. */
@Serializable
data class CraftingRequest(
	/** "Craft code." */
	val code: String,
	/** "Quantity of items to craft." */
	val quantity: Int = 1,
)
