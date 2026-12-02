package com.tellenn.artifacts.api.model.badge

import kotlinx.serialization.Serializable

/** BadgeSchema — a badge catalog entry. */
@Serializable
data class Badge(
	val code: String,
	val season: Int? = null,
	val description: String,
)
