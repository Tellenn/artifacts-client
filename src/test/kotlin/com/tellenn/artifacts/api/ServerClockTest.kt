package com.tellenn.artifacts.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class ServerClockTest {

	private val now = Instant.parse("2026-12-09T10:00:00Z")

	private fun local(): Clock = Clock.fixed(now, ZoneOffset.UTC)

	@Test
	fun `unaligned until it observes the server`() {
		val clock = ServerClock(local())

		assertEquals(Duration.ZERO, clock.offset())
		assertEquals(now, clock.instant())
	}

	@Test
	fun `one observation takes the server time at the round trip's midpoint`() {
		val clock = ServerClock(local())

		// The server answered 1h+1s ahead of us, halfway through a 2s round trip.
		clock.observe(now.plus(Duration.ofHours(1)).plusSeconds(1), now, now.plusSeconds(2))

		assertEquals(Duration.ofHours(1), clock.offset())
		assertEquals(now.plus(Duration.ofHours(1)), clock.instant())
	}

	@Test
	fun `a later observation adjusts the alignment instead of resetting it`() {
		val clock = ServerClock(local())
		clock.observe(now.plus(Duration.ofHours(1)).plusSeconds(1), now, now.plusSeconds(2))

		// Measured on the aligned clock; the server is now 500ms further ahead.
		val startedAt = clock.instant()
		clock.observe(startedAt.plusSeconds(1).plusMillis(500), startedAt, startedAt.plusSeconds(2))

		assertEquals(Duration.ofHours(1).plusMillis(500), clock.offset())
	}

	@Test
	fun `withZone keeps the alignment`() {
		val clock = ServerClock(local())
		clock.observe(now.plus(Duration.ofHours(1)).plusSeconds(1), now, now.plusSeconds(2))

		val tokyo = clock.withZone(ZoneId.of("Asia/Tokyo"))

		assertEquals(clock.instant(), tokyo.instant())
		assertEquals(Duration.ofHours(1), (tokyo as ServerClock).offset())
	}

	@Test
	fun `the MetaApi server read aligns the HTTP clock`() = runTest {
		val engine = MockEngine {
			respond(
				"""
				{"data":{"version":"9.0.0","server_time":"2026-12-09T11:00:00.000Z","max_level":50,
				"max_skill_level":50,"characters_online":1,"rate_limits":[]}}
				""".trimIndent(),
			)
		}
		val clock = ServerClock(local())
		val http = GameApiHttp(GameApiConfig(), GameApiHttp.DEFAULT_JSON, HttpClient(engine), clock = clock)
		val api = GameApi(GameApiConfig(), http)

		val status = api.docs.meta.server()

		assertEquals("9.0.0", status.version)
		assertEquals(Duration.ofHours(1), clock.offset(), "server_time minus the call midpoint")
	}
}
