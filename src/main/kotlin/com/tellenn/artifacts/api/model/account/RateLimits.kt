package com.tellenn.artifacts.api.model.account

import kotlinx.serialization.Serializable

/** RateLimitWindowSchema — usage for one rate-limit window. */
@Serializable
data class RateLimitWindow(
	val limit: Int,
	val remaining: Int,
	val reset: String,
)

/** RateLimitScopeSchema — rate-limit windows for one endpoint scope. */
@Serializable
data class RateLimitScope(
	val second: RateLimitWindow? = null,
	val minute: RateLimitWindow? = null,
	val hour: RateLimitWindow? = null,
	val day: RateLimitWindow? = null,
)

/** RateLimitsDataSchema — rate limits for the authenticated account. */
@Serializable
data class RateLimitsData(
	val account: RateLimitScope,
	val data: RateLimitScope,
	val action: RateLimitScope,
	val simulation: RateLimitScope,
	val assistant: RateLimitScope? = null,
)
