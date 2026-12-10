package com.tellenn.artifacts.api.model.bank

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** BankSchema — bank capacity, expansions and gold balance. */
@Serializable
data class Bank(
	val slots: Int,
	val expansions: Int,
	@SerialName("next_expansion_cost") val nextExpansionCost: Int,
	val gold: Int,
)
