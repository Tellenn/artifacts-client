package com.tellenn.artifacts.api.model.item

import kotlinx.serialization.Serializable

/** An equipped item and its slot (EquipmentItemSchema). */
@Serializable
data class EquipmentItem(
	/** "Item slot." */
	val slot: ItemSlot,
	/** "Item details." */
	val item: Item,
)
