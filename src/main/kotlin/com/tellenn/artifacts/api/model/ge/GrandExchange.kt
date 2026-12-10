package com.tellenn.artifacts.api.model.ge

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** GEOrderType — the type of a Grand Exchange order. */
@Serializable
enum class GEOrderType {
	@SerialName("sell") SELL,
	@SerialName("buy") BUY,
}

/** ItemType — an item category used by Grand Exchange filters. */
@Serializable
enum class ItemType {
	@SerialName("utility") UTILITY,
	@SerialName("body_armor") BODY_ARMOR,
	@SerialName("weapon") WEAPON,
	@SerialName("resource") RESOURCE,
	@SerialName("leg_armor") LEG_ARMOR,
	@SerialName("helmet") HELMET,
	@SerialName("boots") BOOTS,
	@SerialName("shield") SHIELD,
	@SerialName("amulet") AMULET,
	@SerialName("ring") RING,
	@SerialName("artifact") ARTIFACT,
	@SerialName("currency") CURRENCY,
	@SerialName("consumable") CONSUMABLE,
	@SerialName("rune") RUNE,
	@SerialName("bag") BAG,
}

/** GrandExchangeOrder — an open Grand Exchange order (GEOrderSchema). */
@Serializable
data class GrandExchangeOrder(
	val id: String,
	val type: GEOrderType,
	val account: String? = null,
	val code: String,
	val quantity: Int,
	val price: Int,
	@SerialName("created_at") val createdAt: String,
)

/** GrandExchangeOrderHistory — a completed Grand Exchange sale (GEOrderHistorySchema). */
@Serializable
data class GrandExchangeOrderHistory(
	@SerialName("order_id") val orderId: String,
	val seller: String,
	val buyer: String,
	val code: String,
	val quantity: Int,
	val price: Int,
	@SerialName("sold_at") val soldAt: String,
)
