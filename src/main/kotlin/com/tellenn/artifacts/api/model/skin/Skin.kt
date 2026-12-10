package com.tellenn.artifacts.api.model.skin

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** SkinSchema — a character skin catalog entry. */
@Serializable
data class Skin(
	val code: String,
	val name: String,
	val description: String,
	@SerialName("default") val default: Boolean,
	val price: Int? = null,
)
