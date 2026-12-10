package com.tellenn.artifacts.api.model.account

import com.tellenn.artifacts.api.model.shared.SimpleItem
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Where a pending item came from. */
@Serializable
enum class PendingItemSource {
	@SerialName("achievement") ACHIEVEMENT,
	@SerialName("grand_exchange") GRAND_EXCHANGE,
	@SerialName("admin") ADMIN,
	@SerialName("event") EVENT,
	@SerialName("raid") RAID,
	@SerialName("other") OTHER,
}

/** An item/gold delivery waiting to be claimed by any character (PendingItemSchema). */
@Serializable
data class PendingItem(
	val id: String,
	val account: String,
	val source: PendingItemSource,
	@SerialName("source_id") val sourceId: String? = null,
	val description: String,
	val gold: Int = 0,
	val items: List<SimpleItem> = emptyList(),
	@SerialName("created_at") val createdAt: String,
	@SerialName("claimed_at") val claimedAt: String? = null,
)
