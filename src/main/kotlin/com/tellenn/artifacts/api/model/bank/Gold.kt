package com.tellenn.artifacts.api.model.bank

import kotlinx.serialization.Serializable

/** A quantity of gold (GoldSchema). */
@Serializable
data class Gold(
	val quantity: Int,
)
