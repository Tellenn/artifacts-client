package com.tellenn.artifacts.api

import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.delay
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-wide gate that keeps every game API call inside the server's
 * rate-limit windows (roadmap #13).
 *
 * The API answers `429 Too Many Requests` when a bucket is exceeded and tags
 * every response with `X-RateLimit-{Limit,Remaining,Reset}-{second,minute,hour}`
 * (epoch-second resets). Whenever a caller learns a window is exhausted — a
 * 429, or `Remaining == 0` on an ordinary response — it pauses this gate for
 * everyone, so the five character loops wait together instead of hammering the
 * API while it is already refusing them.
 *
 * The pause is a shared deadline, not a queue: concurrent callers with the same
 * reset wait in parallel (never stacked), and a pause requested while someone
 * is already sleeping extends their wait before they proceed.
 */
class RateLimitPacer(
	private val clock: Clock = Clock.systemUTC(),
	private val sleep: suspend (Duration) -> Unit = { delay(it.toMillis()) },
) {
	private val blockedUntil = AtomicReference<Instant?>(null)
	private val generation = AtomicLong(0)

	/**
	 * Waits out the current shared pause; returns immediately when the gate is
	 * open. Safe to call before every request.
	 */
	suspend fun await() {
		while (true) {
			val seen = generation.get()
			val until = blockedUntil.get() ?: return
			val wait = Duration.between(clock.instant(), until)
			if (!wait.isPositive) return
			sleep(wait)
			// A pause requested while we slept may extend the block: wait it too.
			if (generation.get() == seen) return
		}
	}

	/** Pauses every caller for [wait]; a longer pause never shortens an existing one. */
	fun pause(wait: Duration) {
		if (!wait.isPositive) return
		pauseUntil(clock.instant().plus(wait))
	}

	/** Pauses every caller until [instant] (past instants are ignored). */
	fun pauseUntil(instant: Instant) {
		while (true) {
			val current = blockedUntil.get()
			if (current != null && !instant.isAfter(current)) return
			if (blockedUntil.compareAndSet(current, instant)) {
				generation.incrementAndGet()
				return
			}
		}
	}

	/**
	 * Proactive pacing on a normal response: if a rate-limit window reports no
	 * remaining requests, park every caller until it resets (at most [maxWait]).
	 */
	fun paceFrom(headers: Headers, maxWait: Duration) {
		val wait = exhaustedWait(headers) ?: return
		pause(wait.plus(SAFETY_MARGIN).coerceAtMost(maxWait))
	}

	/**
	 * How long to wait before retrying a 429: `Retry-After` when the server sends
	 * one, else the reset of an exhausted window, else [fallback] (exponential
	 * backoff). Padded with a safety margin for clock skew and capped at
	 * [maxWait].
	 */
	fun waitFor(headers: Headers, fallback: Duration, maxWait: Duration): Duration {
		val target = retryAfter(headers) ?: exhaustedWait(headers) ?: fallback
		return target
			.coerceAtLeast(Duration.ZERO)
			.plus(SAFETY_MARGIN)
			.coerceAtMost(maxWait.coerceAtLeast(SAFETY_MARGIN))
	}

	/** `Retry-After`: delay-seconds or an HTTP date. */
	private fun retryAfter(headers: Headers): Duration? =
		headers[HttpHeaders.RetryAfter]?.trim()?.let { raw ->
			raw.toLongOrNull()?.let { Duration.ofSeconds(it) }
				?: runCatching {
					Duration.between(clock.instant(), ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
				}.getOrNull()
		}

	/** The furthest reset among the windows reporting zero remaining requests. */
	private fun exhaustedWait(headers: Headers): Duration? {
		val now = clock.instant()
		return RATE_LIMIT_WINDOWS.mapNotNull { window ->
			val remaining = headers["x-ratelimit-remaining-$window"]?.trim()?.toIntOrNull()
				?: return@mapNotNull null
			if (remaining > 0) return@mapNotNull null
			val reset = headers["x-ratelimit-reset-$window"]?.let(::resetInstant)
				?: return@mapNotNull null
			Duration.between(now, reset).takeIf { it.isPositive }
		}.maxOrNull()
	}

	/** Resets are epoch seconds upstream; tolerate millis and ISO-8601 too. */
	private fun resetInstant(raw: String): Instant? {
		val value = raw.trim()
		return value.toLongOrNull()?.let { number ->
			if (number > EPOCH_MILLIS_THRESHOLD) Instant.ofEpochMilli(number) else Instant.ofEpochSecond(number)
		} ?: runCatching { Instant.parse(value) }.getOrNull()
	}

	companion object {
		/** Padded onto every computed wait, like the timegate's cooldown margin. */
		val SAFETY_MARGIN: Duration = Duration.ofMillis(250)

		/** Windows looked up on each response: second/minute/hour today, day tolerated for forward-compat. */
		val RATE_LIMIT_WINDOWS = listOf("second", "minute", "hour", "day")

		/** Above this, a numeric reset is epoch millis rather than epoch seconds (2026: ~1.8e9s). */
		private const val EPOCH_MILLIS_THRESHOLD = 100_000_000_000L
	}
}
