package com.tellenn.artifacts.api

import io.ktor.http.Headers
import java.time.Instant

/** One game-API throttling window as reported by the `X-RateLimit-*` headers. */
data class RateLimitWindow(
	val window: String,
	val limit: Int,
	val remaining: Int,
	val resetAt: Instant,
)

/**
 * The one parser of the game API's `X-RateLimit-*` response headers (roadmap
 * #13/#24): the [RateLimitPacer] waits on them and the [RateLimitTracker]
 * displays them, so both must read the wire format the same way.
 *
 * Every response carries `X-RateLimit-{Limit,Remaining,Reset}-{second,minute,
 * hour}` with epoch-second resets (millis and ISO-8601 are tolerated).
 */
object RateLimitHeaders {

	/** Windows looked up on each response: second/minute/hour today, day tolerated for forward-compat. */
	val WINDOWS = listOf("second", "minute", "hour", "day")

	/** The window's maximum, when sent. */
	fun limit(headers: Headers, window: String): Int? =
		headers["x-ratelimit-limit-$window"]?.trim()?.toIntOrNull()

	/** Requests left in the window, when sent. */
	fun remaining(headers: Headers, window: String): Int? =
		headers["x-ratelimit-remaining-$window"]?.trim()?.toIntOrNull()

	/** When the window resets, when sent. */
	fun resetAt(headers: Headers, window: String): Instant? =
		headers["x-ratelimit-reset-$window"]?.let(::resetInstant)

	/**
	 * The complete windows a response reports: a window needs its remaining
	 * count and reset; a missing limit falls back to the remaining count.
	 * Incomplete windows are skipped, and an empty result means the response
	 * said nothing usable.
	 */
	fun parse(headers: Headers): List<RateLimitWindow> = WINDOWS.mapNotNull { window ->
		val remaining = remaining(headers, window)?.coerceAtLeast(0) ?: return@mapNotNull null
		val reset = resetAt(headers, window) ?: return@mapNotNull null
		val limit = (limit(headers, window) ?: remaining).coerceAtLeast(0)
		RateLimitWindow(window, limit, remaining.coerceAtMost(limit), reset)
	}

	/** Resets are epoch seconds upstream; tolerate millis and ISO-8601 too. */
	fun resetInstant(raw: String): Instant? {
		val value = raw.trim()
		return value.toLongOrNull()?.let { number ->
			if (number > EPOCH_MILLIS_THRESHOLD) Instant.ofEpochMilli(number) else Instant.ofEpochSecond(number)
		} ?: runCatching { Instant.parse(value) }.getOrNull()
	}

	/** Above this, a numeric reset is epoch millis rather than epoch seconds (2026: ~1.8e9s). */
	private const val EPOCH_MILLIS_THRESHOLD = 100_000_000_000L
}
