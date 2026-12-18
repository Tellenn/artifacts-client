package com.tellenn.artifacts.api

import io.ktor.http.headersOf
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The in-process allowance snapshot: wholesale replacement, honest sources, no fabrication. */
class RateLimitTrackerTest {

	private val now: Instant = Instant.parse("2026-12-18T12:00:00Z")
	private val tracker = RateLimitTracker()

	private fun headers(vararg pairs: Pair<String, String>) =
		headersOf(*pairs.map { (name, value) -> name to listOf(value) }.toTypedArray())

	private fun window(name: String, remaining: Int, resetIn: Long): List<Pair<String, String>> = listOf(
		"x-ratelimit-limit-$name" to "100",
		"x-ratelimit-remaining-$name" to remaining.toString(),
		"x-ratelimit-reset-$name" to now.plusSeconds(resetIn).epochSecond.toString(),
	)

	@Test
	fun `nothing is known before the first observation`() {
		assertNull(tracker.current())
	}

	@Test
	fun `a header set replaces the snapshot wholesale`() {
		tracker.observe(headers(*((window("minute", 80, 60) + window("hour", 900, 3600)).toTypedArray())), now)
		tracker.observe(headers(*(window("minute", 10, 30).toTypedArray())), now.plusSeconds(5))

		val snapshot = tracker.current()!!
		assertEquals(listOf("minute"), snapshot.windows.map { it.window }, "no window survives from the older set")
		assertEquals(10, snapshot.window("minute")!!.remaining)
		assertEquals(now.plusSeconds(5), snapshot.observedAt)
	}

	@Test
	fun `a response with no complete window is ignored`() {
		tracker.observe(headers(*(window("minute", 80, 60).toTypedArray())), now)
		tracker.observe(headers("x-ratelimit-remaining-minute" to "1"), now.plusSeconds(5))

		assertEquals(80, tracker.current()!!.window("minute")!!.remaining)
		assertEquals(now, tracker.current()!!.observedAt)
	}

	@Test
	fun `the source says where the snapshot came from`() {
		tracker.observe(headers(*(window("minute", 80, 60).toTypedArray())), now)
		assertEquals(RateLimitSource.OBSERVED_HEADERS, tracker.current()!!.source)

		tracker.recordUpstream(
			listOf(RateLimitWindow("minute", 100, 70, now.plusSeconds(20))),
			now.plusSeconds(1),
		)
		assertEquals(RateLimitSource.ACCOUNT_RATES, tracker.current()!!.source)

		tracker.recordUpstream(emptyList(), now.plusSeconds(2))
		assertTrue(tracker.current()!!.windows.isNotEmpty(), "an empty upstream answer never erases the snapshot")
	}
}
