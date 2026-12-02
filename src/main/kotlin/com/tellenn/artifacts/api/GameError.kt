package com.tellenn.artifacts.api

import kotlinx.serialization.json.JsonElement

/**
 * The `error` object returned by the game API on failed calls
 * (`ErrorResponseSchema`/`ErrorSchema` in the OpenAPI spec).
 */
@kotlinx.serialization.Serializable
data class GameError(
	val code: Int,
	val message: String,
	/** Additional error data, primarily validation errors: field name -> details. */
	val data: Map<String, JsonElement> = emptyMap(),
)

/** Raised when a game API call fails: HTTP error status or a malformed payload. */
class GameApiException(
	val statusCode: Int,
	val error: GameError? = null,
) : RuntimeException(
	"Game API call failed [status=$statusCode" +
		(error?.let { ", code=${it.code}, message='${it.message}'" } ?: "") + "]",
)
