package com.tellenn.artifacts.observability

import com.tellenn.artifacts.api.ApiErrorReport
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Discord alerter's posting policy: one alert per call signature per
 * window, quiet statuses only as bursts, a rolling per-minute ceiling, never
 * bodies, never a throw. Fixed clock and scripted engine: no real sleep, no
 * real webhook, no Mongo.
 */
class DiscordAlertServiceTest {

	private val clock = MutableClock(Instant.parse("2026-12-28T12:00:00Z"))

	/** Captures every webhook POST; answers like Discord does (204 No Content). */
	private class WebhookSpy {
		val urls = mutableListOf<String>()
		val bodies = mutableListOf<String>()
		val engine = MockEngine { request ->
			urls += request.url.toString()
			bodies += (request.body as TextContent).text
			respond("", HttpStatusCode.NoContent)
		}
	}

	/**
	 * Scripted Discord REST side for the DM delivery: opens the DM channel
	 * (`/users/@me/channels` → id 999), optionally fails message sends one by
	 * one (`sendStatuses`, 204 when exhausted), records urls, auth headers and
	 * bodies.
	 */
	private class DmSpy(
		private val openStatus: HttpStatusCode = HttpStatusCode.OK,
		private val sendStatuses: ArrayDeque<HttpStatusCode> = ArrayDeque(),
	) {
		val urls = mutableListOf<String>()
		val auths = mutableListOf<String?>()
		val bodies = mutableListOf<String>()
		var opens = 0
			private set
		var sends = 0
			private set
		val engine = MockEngine { request ->
			urls += request.url.toString()
			auths += request.headers[HttpHeaders.Authorization]
			bodies += (request.body as TextContent).text
			if (request.url.encodedPath.endsWith("/users/@me/channels")) {
				opens += 1
				respond(if (openStatus.isSuccess()) """{"id":"999"}""" else "", openStatus)
			} else {
				sends += 1
				respond("", sendStatuses.removeFirstOrNull() ?: HttpStatusCode.NoContent)
			}
		}
	}

	private val config = DiscordAlertConfig(webhookUrl = "https://discord.com/api/webhooks/123/test-secret")

	/** DM delivery pair: a bot token plus the user to DM. */
	private val dmConfig = DiscordAlertConfig(botToken = "dm-bot-token", dmUserId = "4242")

	private fun alerter(spy: WebhookSpy) = DiscordAlertService(config, clock, HttpClient(spy.engine))

	/** A failed call; bodies and stack carry markers proving they never reach Discord. */
	private fun report(
		status: Int? = 500,
		path: String = "my/Tellenn/action/move",
		method: String = "POST",
		message: String? = "internal error",
		exception: String? = null,
	) = ApiErrorReport(
		occurredAt = clock.instant(),
		method = method,
		path = path,
		params = emptyMap(),
		statusCode = status,
		errorCode = status,
		message = message,
		errorData = null,
		requestBody = "REQUEST-BODY-MARKER",
		responseBody = "RESPONSE-BODY-MARKER",
		character = "Tellenn",
		exception = exception,
		stackTrace = "STACK-TRACE-MARKER",
	)

	@Test
	fun `a blank webhook keeps the alerter inert`() = runTest {
		val spy = WebhookSpy()
		DiscordAlertService(DiscordAlertConfig(), clock, HttpClient(spy.engine)).record(report())
		assertTrue(spy.bodies.isEmpty(), "no destination configured, nothing must be posted")
	}

	@Test
	fun `the first unexpected error posts one alert with the essentials and no bodies`() = runTest {
		val spy = WebhookSpy()
		alerter(spy).record(report())
		assertEquals(listOf(config.webhookUrl), spy.urls)
		assertEquals(1, spy.bodies.size)
		val body = spy.bodies.single()
		assertTrue(body.contains("Game API 500 error"))
		assertTrue(body.contains("POST my/Tellenn/action/move"))
		assertTrue(body.contains("Tellenn"))
		assertTrue(body.contains("internal error"))
		assertTrue(body.contains("Error code"))
		assertTrue(body.contains("\"timestamp\":\"2026-12-28T12:00:00Z\""))
		assertFalse(body.contains("REQUEST-BODY-MARKER"), "request bodies must never reach Discord")
		assertFalse(body.contains("RESPONSE-BODY-MARKER"), "response bodies must never reach Discord")
		assertFalse(body.contains("STACK-TRACE-MARKER"), "stack traces must never reach Discord")
	}

	@Test
	fun `identical errors inside the window alert exactly once`() = runTest {
		val spy = WebhookSpy()
		val alerter = alerter(spy)
		repeat(3) { alerter.record(report()) }
		assertEquals(1, spy.bodies.size)
	}

	@Test
	fun `the first error after the window reports what piled up`() = runTest {
		val spy = WebhookSpy()
		val alerter = alerter(spy)
		alerter.record(report())
		clock.advance(Duration.ofMinutes(1))
		alerter.record(report())
		clock.advance(Duration.ofMinutes(1))
		alerter.record(report())
		clock.advance(Duration.ofMinutes(4))
		alerter.record(report())
		assertEquals(2, spy.bodies.size)
		assertTrue(spy.bodies.last().contains("3 since the last alert"), "the suppressed repeats must be counted")
	}

	@Test
	fun `quiet statuses below the threshold never post`() = runTest {
		val spy = WebhookSpy()
		val alerter = alerter(spy)
		repeat(9) { alerter.record(report(status = 429)) }
		assertTrue(spy.bodies.isEmpty())
	}

	@Test
	fun `a quiet burst posts one alert and needs a full burst again`() = runTest {
		val spy = WebhookSpy()
		val alerter = alerter(spy)
		repeat(10) { alerter.record(report(status = 429)) }
		assertEquals(1, spy.bodies.size)
		assertTrue(spy.bodies.single().contains("Game API 429 burst"))
		assertTrue(spy.bodies.single().contains("10 within 5 min"))
		repeat(9) { alerter.record(report(status = 429)) }
		assertEquals(1, spy.bodies.size, "a partial second burst stays silent")
		alerter.record(report(status = 429))
		assertEquals(2, spy.bodies.size)
	}

	@Test
	fun `an expired burst window resets the count`() = runTest {
		val spy = WebhookSpy()
		val alerter = alerter(spy)
		repeat(5) { alerter.record(report(status = 499)) }
		clock.advance(Duration.ofMinutes(6))
		repeat(5) { alerter.record(report(status = 499)) }
		assertTrue(spy.bodies.isEmpty(), "5 + 5 across two windows is not a burst")
	}

	@Test
	fun `the per-minute ceiling drops alerts beyond it`() = runTest {
		val spy = WebhookSpy()
		val alerter = alerter(spy)
		repeat(7) { i -> alerter.record(report(path = "my/Tellenn/action/step$i")) }
		assertEquals(5, spy.bodies.size, "max-per-minute is the hard ceiling, whatever the keys")
	}

	@Test
	fun `a failing webhook never throws into the caller`() = runTest {
		val throwing = HttpClient(MockEngine { error("network down") })
		DiscordAlertService(config, clock, throwing).record(report())
		val failing = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
		DiscordAlertService(config, clock, failing).record(report())
	}

	@Test
	fun `a network failure alerts without a status`() = runTest {
		val spy = WebhookSpy()
		alerter(spy).record(
			report(status = null, message = null, exception = "java.net.ConnectException"),
		)
		assertEquals(1, spy.bodies.size)
		assertTrue(spy.bodies.single().contains("Game API network error"))
		assertTrue(spy.bodies.single().contains("ConnectException"))
	}

	@Test
	fun `a bot token with a user id alerts by DM`() = runTest {
		val spy = DmSpy()
		DiscordAlertService(dmConfig, clock, HttpClient(spy.engine)).record(report())
		assertEquals(2, spy.urls.size)
		assertTrue(spy.urls.first().endsWith("/users/@me/channels"), "the DM channel must be opened first")
		assertTrue(spy.urls.last().endsWith("/channels/999/messages"), "the alert must be posted to the opened channel")
		assertEquals(listOf<String?>("Bot dm-bot-token", "Bot dm-bot-token"), spy.auths)
		assertTrue(spy.bodies.first().contains("\"recipient_id\":\"4242\""))
		assertTrue(spy.bodies.last().contains("Game API 500 error"))
		spy.bodies.forEach { body ->
			assertFalse(body.contains("dm-bot-token"), "the bot token must never appear in a payload")
		}
	}

	@Test
	fun `the DM channel is opened once and reused`() = runTest {
		val spy = DmSpy()
		val alerter = DiscordAlertService(dmConfig, clock, HttpClient(spy.engine))
		alerter.record(report(path = "my/Tellenn/action/one"))
		alerter.record(report(path = "my/Tellenn/action/two"))
		assertEquals(1, spy.opens)
		assertEquals(2, spy.sends)
		assertEquals(3, spy.urls.size)
	}

	@Test
	fun `a rejected DM send re-opens the channel next time`() = runTest {
		val spy = DmSpy(sendStatuses = ArrayDeque(listOf(HttpStatusCode.NotFound)))
		val alerter = DiscordAlertService(dmConfig, clock, HttpClient(spy.engine))
		alerter.record(report(path = "my/Tellenn/action/one"))
		alerter.record(report(path = "my/Tellenn/action/two"))
		assertEquals(2, spy.opens, "a dead cached channel must be re-opened, not reused")
		assertEquals(2, spy.sends)
		assertTrue(spy.urls[1].endsWith("/channels/999/messages"))
		assertTrue(spy.urls[2].endsWith("/users/@me/channels"))
	}

	@Test
	fun `a refused DM channel never throws and sends nothing`() = runTest {
		val spy = DmSpy(openStatus = HttpStatusCode.Forbidden)
		DiscordAlertService(dmConfig, clock, HttpClient(spy.engine)).record(report())
		assertEquals(1, spy.urls.size, "only the channel open was attempted")
		assertEquals(0, spy.sends)
	}

	@Test
	fun `both a webhook and a DM receive the same alert`() = runTest {
		val urls = mutableListOf<String>()
		val bodies = mutableListOf<String>()
		val engine = MockEngine { request ->
			urls += request.url.toString()
			bodies += (request.body as TextContent).text
			if (request.url.encodedPath.endsWith("/users/@me/channels")) respond("""{"id":"999"}""")
			else respond("", HttpStatusCode.NoContent)
		}
		val alerter = DiscordAlertService(
			DiscordAlertConfig(
				webhookUrl = "https://discord.com/api/webhooks/123/test-secret",
				botToken = "dm-bot-token",
				dmUserId = "4242",
			),
			clock,
			HttpClient(engine),
		)
		alerter.record(report())
		assertEquals(3, urls.size)
		assertEquals("https://discord.com/api/webhooks/123/test-secret", urls[0])
		assertTrue(urls[1].endsWith("/users/@me/channels"))
		assertTrue(urls[2].endsWith("/channels/999/messages"))
		assertEquals(bodies[0], bodies[2], "the channel post and the DM carry the same payload")
	}
}

private class MutableClock(start: Instant) : Clock() {
	private var now: Instant = start

	override fun getZone(): ZoneId = ZoneOffset.UTC

	override fun withZone(zone: ZoneId): Clock = this

	override fun instant(): Instant = now

	fun advance(duration: Duration) {
		now = now.plus(duration)
	}
}
