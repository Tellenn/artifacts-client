package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.shared.SimpleItem
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Rate-limit resilience at the transport level (roadmap #13, docs/bugs.md
 * 2026-12-07 429 entry): every 429 attempt is recorded, the whole crew waits
 * for the window, and the call retries instead of spamming the API.
 */
class RateLimitRetryTest {

	private val now: Instant = Instant.parse("2026-12-09T12:00:00Z")
	private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

	/** `headersOf` only takes one string pair at a time; tests usually need several. */
	private fun headers(vararg pairs: Pair<String, String>) =
		headersOf(*pairs.map { (name, value) -> name to listOf(value) }.toTypedArray())

	private fun http(
		engine: MockEngine,
		recorder: ApiErrorRecorder = ApiErrorRecorder.NONE,
		tracker: RateLimitTracker = RateLimitTracker(),
	) = GameApiHttp(
		GameApiConfig(),
		GameApiHttp.DEFAULT_JSON,
		HttpClient(engine),
		recorder,
		clock = ServerClock(clock),
		pacer = RateLimitPacer(clock),
		tracker = tracker,
	)

	private fun itemJson() = """{"data":{"code":"copper_ore","quantity":3}}"""

	@Test
	fun `a 429 waits Retry-After and then retries`() = runTest {
		var calls = 0
		val engine = MockEngine {
			calls += 1
			if (calls == 1) {
				respond(
					"""{"error":"Rate limit exceeded: 10 per 1 second"}""",
					HttpStatusCode.TooManyRequests,
					headers("Retry-After" to "2"),
				)
			} else {
				respond(itemJson())
			}
		}

		val result = http(engine).get<SimpleItem>("items/copper_ore")

		assertEquals(SimpleItem("copper_ore", 3), result)
		assertEquals(2, calls, "the 429 must be retried, not surfaced")
		assertEquals(2_250L, currentTime, "the Retry-After delay plus the safety margin")
	}

	@Test
	fun `a 429 without Retry-After waits for the exhausted window reset`() = runTest {
		var calls = 0
		val engine = MockEngine {
			calls += 1
			if (calls == 1) {
				respond(
					"""{"error":"Rate limit exceeded"}""",
					HttpStatusCode.TooManyRequests,
					headers(
						"x-ratelimit-remaining-second" to "0",
						"x-ratelimit-reset-second" to now.plusSeconds(4).epochSecond.toString(),
					),
				)
			} else {
				respond(itemJson())
			}
		}

		http(engine).get<SimpleItem>("items/copper_ore")

		assertEquals(4_250L, currentTime)
	}

	@Test
	fun `a 429 without rate-limit headers backs off exponentially`() = runTest {
		var calls = 0
		val engine = MockEngine {
			calls += 1
			if (calls == 1) respond("""{"error":"Rate limit exceeded"}""", HttpStatusCode.TooManyRequests)
			else respond(itemJson())
		}

		http(engine).get<SimpleItem>("items/copper_ore")

		assertEquals(1_250L, currentTime, "1s base backoff plus the safety margin")
	}

	@Test
	fun `retries are bounded and every 429 attempt is recorded`() = runTest {
		val reports = mutableListOf<ApiErrorReport>()
		var calls = 0
		val engine = MockEngine {
			calls += 1
			respond("""{"error":"Rate limit exceeded"}""", HttpStatusCode.TooManyRequests)
		}

		val failure = assertFailsWith<GameApiException> {
			http(engine, ApiErrorRecorder { reports += it }).get<SimpleItem>("items/copper_ore")
		}

		assertEquals(429, failure.statusCode)
		assertEquals(4, calls, "the initial call plus three retries")
		assertEquals(4, reports.size, "every rate-limited attempt is an API error")
		assertTrue(reports.all { it.statusCode == 429 }, "each report carries the 429")
		assertTrue(reports.all { it.path == "items/copper_ore" })
	}

	@Test
	fun `a 429 parks the parallel calls too instead of letting them spam`() = runTest {
		val scheduler = testScheduler
		var calls = 0
		val engine = MockEngine {
			calls += 1
			if (calls == 1) {
				respond(
					"""{"error":"Rate limit exceeded"}""",
					HttpStatusCode.TooManyRequests,
					headers("Retry-After" to "2"),
				)
			} else {
				respond(itemJson())
			}
		}
		val api = http(engine)

		listOf(
			async { api.get<SimpleItem>("items/a") },
			async { api.get<SimpleItem>("items/b") },
		).awaitAll()

		assertEquals(3, calls)
		assertEquals(2_250L, scheduler.currentTime, "one shared wait, not one wait per caller")
	}

	@Test
	fun `an exhausted window header paces the next call before it is sent`() = runTest {
		val scheduler = testScheduler
		val sentAt = mutableListOf<Long>()
		var calls = 0
		val engine = MockEngine {
			calls += 1
			sentAt += scheduler.currentTime
			if (calls == 1) {
				respond(
					itemJson(),
					headers = headers(
						"x-ratelimit-remaining-second" to "0",
						"x-ratelimit-reset-second" to now.plusSeconds(2).epochSecond.toString(),
					),
				)
			} else {
				respond(itemJson())
			}
		}
		val api = http(engine)

		api.get<SimpleItem>("items/a")
		api.get<SimpleItem>("items/b")

		assertEquals(listOf(0L, 2_250L), sentAt)
	}

	@Test
	fun `a successful call is not delayed by its healthy headers`() = runTest {
		val engine = MockEngine {
			respond(
				itemJson(),
				headers = headers(
					"x-ratelimit-remaining-second" to "9",
					"x-ratelimit-reset-second" to now.plusSeconds(1).epochSecond.toString(),
				),
			)
		}

		val api = http(engine)

		api.get<SimpleItem>("items/a")
		api.get<SimpleItem>("items/b")

		assertTrue(currentTime == 0L, "healthy headers must not pace anything, got ${currentTime}ms")
	}

	@Test
	fun `every response feeds the shared rate-limit tracker`() = runTest {
		val tracker = RateLimitTracker()
		val engine = MockEngine {
			respond(
				itemJson(),
				headers = headers(
					"x-ratelimit-limit-minute" to "100",
					"x-ratelimit-remaining-minute" to "42",
					"x-ratelimit-reset-minute" to now.plusSeconds(30).epochSecond.toString(),
				),
			)
		}

		http(engine, tracker = tracker).get<SimpleItem>("items/a")

		val snapshot = checkNotNull(tracker.current()) { "the response must feed the tracker" }
		assertEquals(42, snapshot.window("minute")?.remaining)
		assertEquals(100, snapshot.window("minute")?.limit)
		assertEquals(RateLimitSource.OBSERVED_HEADERS, snapshot.source)
		assertEquals(now, snapshot.observedAt, "the shared server clock stamps the observation")
	}
}
