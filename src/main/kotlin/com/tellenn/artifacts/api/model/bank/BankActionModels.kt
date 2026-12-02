package com.tellenn.artifacts.api.model.bank

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CooledAction
import com.tellenn.artifacts.api.model.shared.SimpleItem
import kotlinx.serialization.Serializable

/** DepositWithdrawGoldSchema — "Quantity of gold." */
@Serializable
data class DepositWithdrawGoldRequest(
	/** "Quantity of gold." */
	val quantity: Int,
)

/** BankExtensionSchema — details of a purchased bank expansion. */
@Serializable
data class BankExtension(
	/** "Price of the bank extension." */
	val price: Int,
)

/** BankGoldTransactionSchema — result of depositing or withdrawing gold. */
@Serializable
data class BankGoldActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Bank details." */
	val bank: Gold,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** BankItemTransactionSchema — result of depositing or withdrawing items. */
@Serializable
data class BankItemActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Items details." */
	val items: List<SimpleItem>,
	/** "Items in your banks." */
	val bank: List<SimpleItem>,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** BankExtensionTransactionSchema — result of buying a bank expansion. */
@Serializable
data class BankExpansionActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Transaction details." */
	val transaction: BankExtension,
	/** "Player details." */
	val character: Character,
) : CooledAction
