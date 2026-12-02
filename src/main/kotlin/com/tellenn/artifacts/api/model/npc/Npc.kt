package com.tellenn.artifacts.api.model.npc

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** NPCType — the category of an NPC. */
@Serializable
enum class NPCType {
	@SerialName("merchant") MERCHANT,
	@SerialName("trader") TRADER,
}

/** SimpleNPCItemSchema — an item traded by an NPC. */
@Serializable
data class SimpleNPCItem(
	val code: String,
	val currency: String,
	@SerialName("buy_price") val buyPrice: Int? = null,
	@SerialName("sell_price") val sellPrice: Int? = null,
)

/** NPCSchema — an NPC catalog entry. */
@Serializable
data class NPC(
	val name: String,
	val code: String,
	val description: String,
	val type: NPCType,
	val items: List<SimpleNPCItem> = emptyList(),
)

/** NPCItemSchema — an NPC item listing with buy and sell prices. */
@Serializable
data class NPCItem(
	val code: String,
	val npc: String,
	val currency: String,
	@SerialName("buy_price") val buyPrice: Int? = null,
	@SerialName("sell_price") val sellPrice: Int? = null,
)
