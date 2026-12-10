package com.tellenn.artifacts.api.model.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Equipment and utility slots accepted by equip and unequip actions (ItemSlot). */
@Serializable
enum class ItemSlot {
	@SerialName("weapon") WEAPON,
	@SerialName("shield") SHIELD,
	@SerialName("helmet") HELMET,
	@SerialName("body_armor") BODY_ARMOR,
	@SerialName("leg_armor") LEG_ARMOR,
	@SerialName("boots") BOOTS,
	@SerialName("ring1") RING1,
	@SerialName("ring2") RING2,
	@SerialName("amulet") AMULET,
	@SerialName("artifact1") ARTIFACT1,
	@SerialName("artifact2") ARTIFACT2,
	@SerialName("artifact3") ARTIFACT3,
	@SerialName("utility1") UTILITY1,
	@SerialName("utility2") UTILITY2,
	@SerialName("bag") BAG,
	@SerialName("rune") RUNE,
}
