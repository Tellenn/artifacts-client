package com.tellenn.artifacts.api.model.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** DropRateSchema — an item drop with its chance rate and quantity range. */
@Serializable
data class DropRate(
	val code: String,
	val rate: Int,
	@SerialName("min_quantity") val minQuantity: Int,
	@SerialName("max_quantity") val maxQuantity: Int,
)
