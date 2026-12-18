package com.tellenn.artifacts.api

import io.ktor.http.headersOf
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The one wire-format reader of the X-RateLimit-* headers, shared by the pacer and the tracker. */
class RateLimitHeadersTest {

	private val now: Instant = Instant.parse("2026-12-18T12:00:00Z")

	private fun headers(vararg pairs: Pair<String, String>) =
		headersOf(*pairs.map { (name, value) -> name to listOf(value) }.toTypedArray())

	@Test
	fun `parses every complete window with its limit, remaining and reset`() {
		val parsed = RateLimitHeaders.parse(
			headers(
				"x-ratelimit-limit-second" to "10",
				"x-ratelimit-remaining-second" to "9",
				"x-ratelimit-reset-second" to now.plusSeconds(1).epochSecond.toString(),
				"x-ratelimit-limit-minute" to "100",
				"x-ratelimit-remaining-minute" to "42",
				"x-ratelimit-reset-minute" to now.plusSeconds(30).epochSecond.toString(),
				"x-ratelimit-limit-hour" to "2000",
				"x-ratelimit-remaining-hour" to "1999",
				"x-ratelimit-reset-hour" to now.plusSeconds(3600).epochSecond.toString(),
			),
		)

		assertEquals(listOf("second", "minute", "hour"), parsed.map { it.window })
		assertEquals(RateLimitWindow("minute", 100, 42, now.plusSeconds(30)), parsed[1])
	}

	@Test
	fun `tolerates epoch millis and ISO-8601 resets`() {
		val millis = RateLimitHeaders.parse(
			headers(
				"x-ratelimit-remaining-second" to "1",
				"x-ratelimit-reset-second" to now.plusSeconds(2).toEpochMilli().toString(),
			),
		)
		val iso = RateLimitHeaders.parse(
			headers(
				"x-ratelimit-remaining-second" to "1",
				"x-ratelimit-reset-second" to now.plusSeconds(3).toString(),
			),
		)

		assertEquals(now.plusSeconds(2), millis.single().resetAt)
		assertEquals(now.plusSeconds(3), iso.single().resetAt)
	}

	@Test
	fun `skips incomplete and unknown windows`() {
		val parsed = RateLimitHeaders.parse(
			headers(
				"x-ratelimit-remaining-minute" to "5", // no reset
				"x-ratelimit-limit-hour" to "1000", // no remaining, no reset
				"x-ratelimit-remaining-century" to "3",
				"x-ratelimit-reset-century" to now.epochSecond.toString(),
				"x-ratelimit-remaining-second" to "not-a-number",
			),
		)

		assertTrue(parsed.isEmpty(), "nothing complete was sent")
	}

	@Test
	fun `clamps remaining into the limit and defaults a missing limit to remaining`() {
		val clamped = RateLimitHeaders.parse(
			headers(
				"x-ratelimit-limit-minute" to "10",
				"x-ratelimit-remaining-minute" to "12",
				"x-ratelimit-reset-minute" to now.epochSecond.toString(),
			),
		).single()
		val noLimit = RateLimitHeaders.parse(
			headers(
				"x-ratelimit-remaining-hour" to "7",
				"x-ratelimit-reset-hour" to now.epochSecond.toString(),
			),
		).single()

		assertEquals(10, clamped.limit)
		assertEquals(10, clamped.remaining)
		assertEquals(7, noLimit.limit)
		assertEquals(7, noLimit.remaining)
	}

	@Test
	fun `an unparseable reset is null, not an exception`() {
		assertNull(RateLimitHeaders.resetInstant("never"))
	}
}
