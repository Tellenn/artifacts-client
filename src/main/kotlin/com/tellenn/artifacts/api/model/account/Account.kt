package com.tellenn.artifacts.api.model.account

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** AccountStatus — the contributor status of an account. */
@Serializable
enum class AccountStatus {
	@SerialName("standard") STANDARD,
	@SerialName("founder") FOUNDER,
	@SerialName("gold_founder") GOLD_FOUNDER,
	@SerialName("vip_founder") VIP_FOUNDER,
	@SerialName("goblin1") GOBLIN1,
}

/** MyAccountDetails — private details for the authenticated account. */
@Serializable
data class MyAccountDetails(
	val username: String,
	val email: String,
	val member: Boolean,
	@SerialName("member_expiration") val memberExpiration: String? = null,
	val status: AccountStatus,
	val badges: List<String> = emptyList(),
	val skins: List<String>,
	val gems: Int,
	@SerialName("member_token") val memberToken: Int = 0,
	@SerialName("achievements_points") val achievementsPoints: Int,
	val banned: Boolean,
	@SerialName("ban_reason") val banReason: String? = null,
)

/** AccountDetails — public details for an account. */
@Serializable
data class AccountDetails(
	val username: String,
	val member: Boolean,
	val status: AccountStatus,
	val badges: List<String> = emptyList(),
	val skins: List<String>,
	@SerialName("achievements_points") val achievementsPoints: Int,
	val banned: Boolean,
	@SerialName("ban_reason") val banReason: String? = null,
)
