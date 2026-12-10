package com.tellenn.artifacts.api.model.npc

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CooledAction
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** NpcMerchantBuySchema — request shape shared by NPC buy and sell actions. */
@Serializable
data class NpcMerchantBuyRequest(
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
)

/** NpcItemTransactionSchema — details of an NPC merchant transaction. */
@Serializable
data class NpcItemTransaction(
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
	/** "Currency used for the transaction." */
	val currency: String,
	/** "Item price." */
	val price: Int,
	/** "Total price of the transaction." */
	@SerialName("total_price") val totalPrice: Int,
)

/** NpcMerchantTransactionSchema — result of an NPC buy or sell action. */
@Serializable
data class NpcTransactionActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Transaction details." */
	val transaction: NpcItemTransaction,
	/** "Character details." */
	val character: Character,
) : CooledAction
