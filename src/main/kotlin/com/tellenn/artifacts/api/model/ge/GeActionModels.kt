package com.tellenn.artifacts.api.model.ge

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CooledAction
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** GEBuyOrderSchema — "Schema for buying from a sell order." */
@Serializable
data class GeBuyOrderRequest(
	/** "Order id." */
	val id: String,
	/** "Item quantity." */
	val quantity: Int,
)

/** GEOrderCreationSchema — "Schema for creating a sell order." */
@Serializable
data class GeOrderCreationRequest(
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
	/** "Item price per unit." */
	val price: Int,
)

/** GECancelOrderSchema — identifies an order to cancel. */
@Serializable
data class GeCancelOrderRequest(
	/** "Order id." */
	val id: String,
)

/** GEBuyOrderCreationSchema — "Schema for creating a buy order." */
@Serializable
data class GeBuyOrderCreationRequest(
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
	/** "Item price per unit." */
	val price: Int,
)

/** GEFillBuyOrderSchema — "Schema for filling a buy order (selling items to a buy order)." */
@Serializable
data class GeFillBuyOrderRequest(
	/** "Buy order id." */
	val id: String,
	/** "Item quantity to sell." */
	val quantity: Int,
)

/** GETransactionSchema — details of a completed Grand Exchange transaction. */
@Serializable
data class GeTransaction(
	/** "Order id." */
	val id: String,
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
	/** "Item price." */
	val price: Int,
	/** "Total price of the transaction." */
	@SerialName("total_price") val totalPrice: Int,
)

/** GEOrderCreatedSchema — details of a newly created Grand Exchange order. */
@Serializable
data class GeOrderCreated(
	/** "Order id." */
	val id: String,
	/** "Order created at." */
	@SerialName("created_at") val createdAt: String,
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
	/** "Item price per unit." */
	val price: Int,
	/** "Total price." */
	@SerialName("total_price") val totalPrice: Int,
)

/** GETransactionListSchema — result of buying, filling or cancelling an order. */
@Serializable
data class GeTransactionActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Transaction details." */
	val order: GeTransaction,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** GEOrderTransactionSchema — result of creating a buy or sell order. */
@Serializable
data class GeCreateOrderActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Order details." */
	val order: GeOrderCreated,
	/** "Player details." */
	val character: Character,
) : CooledAction
