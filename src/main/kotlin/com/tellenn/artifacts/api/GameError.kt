package com.tellenn.artifacts.api

import kotlinx.serialization.json.JsonElement
import java.time.Duration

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

/**
 * The human-readable cause of a failure: the game API's status and error when
 * there is one, the exception's own message (or class) otherwise. Shared by
 * everything that reports why something failed — the engine's retry
 * objective, a failed manual order's report.
 */
fun causeOf(failure: Throwable): String = when (failure) {
	is GameApiException -> buildString {
		append("HTTP ").append(failure.statusCode)
		failure.error?.let { append(" (").append(it.code).append("): ").append(it.message) }
	}
	else -> failure.message ?: failure.javaClass.simpleName
}

/** The game's "character is in cooldown" status. */
const val COOLDOWN_STATUS: Int = 499

/** The game's "missing required item(s)" status: an action asked for stock that is not there. */
const val MISSING_ITEMS_STATUS: Int = 478

/**
 * The game's "item not found" status: an action asked for a code the bank
 * holds none of. The zero-stock twin of [MISSING_ITEMS_STATUS] — 478 answers
 * "some, but not enough", this one "none at all", which is what another
 * character taking the **last** copy of a banked code leaves behind.
 */
const val ITEM_NOT_FOUND_STATUS: Int = 404

/**
 * The pending cooldown of a 499 rejection, parsed from the game's
 * "The character is in cooldown: N seconds remaining." message; null for any
 * other failure, or when the message carries no duration.
 */
fun GameApiException.remainingCooldown(): Duration? {
	if (statusCode != COOLDOWN_STATUS) return null
	val seconds = SECONDS_RE.find(error?.message.orEmpty())?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
	return Duration.ofMillis((seconds * 1000).toLong())
}

private val SECONDS_RE = Regex("([0-9]+(?:\\.[0-9]+)?) seconds remaining")
