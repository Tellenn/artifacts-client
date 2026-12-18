package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.RateLimitPacer
import com.tellenn.artifacts.api.RateLimitTracker
import com.tellenn.artifacts.api.RateLimitWindow
import com.tellenn.artifacts.api.ServerClock
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The header indicator's read side (roadmap #24): zero cost while a snapshot
 * exists, one coalesced fallback read per minute when it does not, and honest
 * stale/unknown states. Fixed clock and scripted engine: no real sleep, no
 * token, no Mongo.
 */
class RateLimitReportServiceTest {

	private val start: Instant = Instant.parse("2026-12-18T12:00:00Z")
	private val clock = MutableClock(start)
	private val serverClock = ServerClock(clock)
	private val config = RateLimitConfig(refreshInterval = Duration.ofMinutes(1))

	private fun headers(name: String, remaining: Int, resetIn: Long) = headersOf(
		"x-ratelimit-limit-$name" to listOf("100"),
		"x-ratelimit-remaining-$name" to listOf(remaining.toString()),
		"x-ratelimit-reset-$name" to listOf(clock.instant().plusSeconds(resetIn).epochSecond.toString()),
	)

	private fun gameApi(engine: MockEngine): GameApi {
		val gameConfig = GameApiConfig(token = "test-token")
		return GameApi(
			gameConfig,
			GameApiHttp(
				gameConfig,
				GameApiHttp.DEFAULT_JSON,
				HttpClient(engine),
				clock = serverClock,
				pacer = RateLimitPacer(clock),
			),
		)
	}

	private fun indicator(
		tracker: RateLimitTracker = RateLimitTracker(),
		engine: MockEngine,
		token: String = "test-token",
	) = RateLimitReportService(tracker, gameApi(engine), GameApiConfig(token = token), config, serverClock)

	/** A `/my/rates` answer: the account scope carries windows, the other scopes stay empty. */
	private fun ratesJson(remaining: Int = 55): String {
		val second = clock.instant().plusSeconds(1).epochSecond
		val minute = clock.instant().plusSeconds(30).epochSecond
		val hour = clock.instant().plusSeconds(600).epochSecond
		return """{"data":{"account":{"second":{"limit":10,"remaining":9,"reset":"$second"},"minute":{"limit":100,"remaining":$remaining,"reset":"$minute"},"hour":{"limit":2000,"remaining":1900,"reset":"$hour"}},"data":{},"action":{},"simulation":{}}}"""
	}

	@Test
	fun `an observed snapshot is served with no upstream call`() = runTest {
		var calls = 0
		val engine = MockEngine { calls += 1; respond(ratesJson()) }
		val tracker = RateLimitTracker()
		tracker.observe(headers("minute", 42, 30), clock.instant())

		val view = indicator(tracker, engine).view()

		assertEquals(0, calls, "the indicator never costs a call while a snapshot exists")
		assertTrue(view.available)
		assertEquals("OBSERVED_HEADERS", view.source)
		assertEquals(42, view.windows.single().remaining)
	}

	@Test
	fun `concurrent viewers share one fallback read`() = runTest {
		var calls = 0
		val engine = MockEngine { calls += 1; respond(ratesJson()) }
		val indicator = indicator(engine = engine)

		(1..5).map { async { indicator.view() } }.awaitAll()

		assertEquals(1, calls, "one upstream read, however many viewers")
		val view = indicator.view()
		assertEquals("ACCOUNT_RATES", view.source)
		assertEquals(1, calls, "the fallback is not repeated once a snapshot exists")
	}

	@Test
	fun `the fallback retries only after the interval`() = runTest {
		var calls = 0
		val engine = MockEngine {
			calls += 1
			respond("""{"error":{"code":500,"message":"boom"}}""", HttpStatusCode.InternalServerError)
		}
		val indicator = indicator(engine = engine)

		assertFalse(indicator.view().available)
		assertEquals(1, calls)
		indicator.view()
		assertEquals(1, calls, "no retry before the interval")
		clock.advance(Duration.ofSeconds(61))
		indicator.view()
		assertEquals(2, calls)
	}

	@Test
	fun `no token means no fallback call and an honest unknown`() = runTest {
		var calls = 0
		val engine = MockEngine { calls += 1; respond(ratesJson()) }

		val view = indicator(engine = engine, token = "").view()

		assertEquals(0, calls, "the token-less context stays inert")
		assertFalse(view.available)
		assertNull(view.source)
		assertNull(view.observedAt)
		assertTrue(view.windows.isEmpty())
	}

	@Test
	fun `windows keep the canonical order and countdowns clamp at zero`() = runTest {
		val tracker = RateLimitTracker()
		tracker.recordUpstream(
			listOf(
				RateLimitWindow("hour", 2000, 0, clock.instant().minusSeconds(5)),
				RateLimitWindow("second", 10, 9, clock.instant().plusSeconds(1)),
				RateLimitWindow("minute", 100, 50, clock.instant().plusSeconds(30)),
			),
			clock.instant(),
		)

		val view = indicator(tracker, MockEngine { respond(ratesJson()) }).view()

		assertEquals(listOf("second", "minute", "hour"), view.windows.map { it.window })
		assertEquals(1L, view.windows[0].resetInSeconds)
		assertEquals(30L, view.windows[1].resetInSeconds)
		assertEquals(0L, view.windows[2].resetInSeconds, "a passed reset clamps to zero, never negative")
		assertEquals(0, view.windows[2].remaining)
		assertEquals(2000, view.windows[2].limit, "an exhausted window keeps its limit")
	}

	@Test
	fun `an old snapshot is stale, kept, and never re-read`() = runTest {
		var calls = 0
		val engine = MockEngine { calls += 1; respond(ratesJson()) }
		val tracker = RateLimitTracker()
		tracker.observe(headers("minute", 42, 30), clock.instant().minusSeconds(120))

		val view = indicator(tracker, engine).view()

		assertTrue(view.stale)
		assertEquals(120L, view.ageSeconds)
		assertEquals(42, view.windows.single().remaining)
		assertEquals(0, calls, "stale is displayed, never re-read in a loop")
	}

	@Test
	fun `an upstream failure never escapes`() = runTest {
		val engine = MockEngine { throw java.io.IOException("offline") }

		val view = indicator(engine = engine).view()

		assertFalse(view.available)
	}
}

/** A clock the test moves by hand: the one-minute coalescing needs no real sleep. */
private class MutableClock(private var now: Instant) : Clock() {
	override fun getZone(): ZoneId = ZoneOffset.UTC
	override fun withZone(zone: ZoneId): Clock = this
	override fun instant(): Instant = now
	fun advance(by: Duration) {
		now = now.plus(by)
	}
}
