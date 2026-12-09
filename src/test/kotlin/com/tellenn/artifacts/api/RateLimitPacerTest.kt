package com.tellenn.artifacts.api

import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class RateLimitPacerTest {

	private val now: Instant = Instant.parse("2026-12-09T12:00:00Z")
	private val fixedClock: Clock = Clock.fixed(now, ZoneOffset.UTC)

	/** `headersOf` only takes one string pair at a time; tests usually need several. */
	private fun headers(vararg pairs: Pair<String, String>) =
		headersOf(*pairs.map { (name, value) -> name to listOf(value) }.toTypedArray())

	@Test
	fun `an open gate never sleeps`() = runTest {
		RateLimitPacer(fixedClock).await()

		assertEquals(0L, currentTime)
	}

	@Test
	fun `a pause is waited out`() = runTest {
		val pacer = RateLimitPacer(fixedClock)

		pacer.pause(Duration.ofSeconds(5))
		pacer.await()

		assertEquals(5_000L, currentTime)
	}

	@Test
	fun `parallel callers share one pause instead of stacking it`() = runTest {
		val pacer = RateLimitPacer(fixedClock)
		pacer.pause(Duration.ofSeconds(5))

		val first = async { pacer.await() }
		val second = async { pacer.await() }
		first.await()
		second.await()

		assertEquals(5_000L, currentTime, "both wait in parallel on the same deadline")
	}

	@Test
	fun `a longer pause never shortens the current one`() = runTest {
		val pacer = RateLimitPacer(fixedClock)

		pacer.pause(Duration.ofSeconds(5))
		pacer.pause(Duration.ofSeconds(2))
		pacer.await()

		assertEquals(5_000L, currentTime)
	}

	@Test
	fun `a pause requested during a sleep extends the wait`() = runTest {
		var clockNow = now
		lateinit var pacer: RateLimitPacer
		val sleeps = mutableListOf<Duration>()
		pacer = RateLimitPacer(
			clock = object : Clock() {
				override fun getZone(): ZoneId = ZoneOffset.UTC
				override fun withZone(zone: ZoneId?): Clock = this
				override fun instant(): Instant = clockNow
			},
			sleep = { wait ->
				sleeps += wait
				clockNow = clockNow.plus(wait)
				if (sleeps.size == 1) pacer.pause(Duration.ofSeconds(3))
			},
		)
		pacer.pause(Duration.ofSeconds(5))

		pacer.await()

		assertEquals(listOf(Duration.ofSeconds(5), Duration.ofSeconds(3)), sleeps)
	}

	@Test
	fun `waitFor prefers Retry-After`() {
		val pacer = RateLimitPacer(fixedClock)

		val wait = pacer.waitFor(
			headers(
				"Retry-After" to "2",
				"x-ratelimit-remaining-second" to "0",
				"x-ratelimit-reset-second" to now.plusSeconds(30).epochSecond.toString(),
			),
			fallback = Duration.ofSeconds(9),
			maxWait = Duration.ofMinutes(1),
		)

		assertEquals(Duration.ofSeconds(2).plus(RateLimitPacer.SAFETY_MARGIN), wait)
	}

	@Test
	fun `waitFor uses the furthest exhausted window reset`() {
		val pacer = RateLimitPacer(fixedClock)
		val headers = headers(
			"x-ratelimit-remaining-second" to "0",
			"x-ratelimit-reset-second" to now.plusSeconds(1).epochSecond.toString(),
			"x-ratelimit-remaining-minute" to "0",
			"x-ratelimit-reset-minute" to now.plusSeconds(30).epochSecond.toString(),
			"x-ratelimit-remaining-hour" to "100",
			"x-ratelimit-reset-hour" to now.plusSeconds(3600).epochSecond.toString(),
		)

		val wait = pacer.waitFor(headers, fallback = Duration.ofSeconds(9), maxWait = Duration.ofMinutes(1))

		assertEquals(Duration.ofSeconds(30).plus(RateLimitPacer.SAFETY_MARGIN), wait)
	}

	@Test
	fun `waitFor falls back to backoff without headers`() {
		val pacer = RateLimitPacer(fixedClock)

		val wait = pacer.waitFor(headersOf(), fallback = Duration.ofSeconds(4), maxWait = Duration.ofMinutes(1))

		assertEquals(Duration.ofSeconds(4).plus(RateLimitPacer.SAFETY_MARGIN), wait)
	}

	@Test
	fun `waitFor caps a far window at maxWait`() {
		val pacer = RateLimitPacer(fixedClock)
		val headers = headers(
			"x-ratelimit-remaining-hour" to "0",
			"x-ratelimit-reset-hour" to now.plusSeconds(3600).epochSecond.toString(),
		)

		val wait = pacer.waitFor(headers, fallback = Duration.ofSeconds(1), maxWait = Duration.ofMinutes(5))

		assertEquals(Duration.ofMinutes(5), wait, "an hour-long window is re-checked in chunks")
	}

	@Test
	fun `paceFrom parks on an exhausted window`() = runTest {
		val pacer = RateLimitPacer(fixedClock)

		pacer.paceFrom(
			headers(
				"x-ratelimit-remaining-second" to "0",
				"x-ratelimit-reset-second" to now.plusSeconds(2).epochSecond.toString(),
			),
			maxWait = Duration.ofMinutes(1),
		)
		pacer.await()

		assertEquals(2_250L, currentTime)
	}

	@Test
	fun `paceFrom ignores a window that still has requests`() = runTest {
		val pacer = RateLimitPacer(fixedClock)

		pacer.paceFrom(
			headers(
				"x-ratelimit-remaining-second" to "9",
				"x-ratelimit-reset-second" to now.plusSeconds(1).epochSecond.toString(),
			),
			maxWait = Duration.ofMinutes(1),
		)
		pacer.await()

		assertEquals(0L, currentTime)
	}
}
