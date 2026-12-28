package com.tellenn.artifacts.observability

import com.tellenn.artifacts.api.ApiErrorRecorder
import com.tellenn.artifacts.api.ApiErrorReport
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.ArrayDeque

/**
 * Discord alerter on failed game API calls: a second recorder next to
 * [MongoApiErrorStore], fanned out by the composite recorder wired in
 * `GameApiConfiguration`.
 *
 * Delivery targets, independently configured (a channel post, a DM, or both):
 *  - a **webhook** ([DiscordAlertConfig.webhookUrl]) — posts to a channel,
 *    the lightweight option;
 *  - a **headless bot** ([DiscordAlertConfig.botToken] +
 *    [DiscordAlertConfig.dmUserId]) — opens the DM channel once
 *    (`POST /users/@me/channels`, cached for the process lifetime) and posts
 *    the same payload to it. No gateway connection, no intents: sending DMs
 *    is two REST calls, and the bot just needs to share a server with the
 *    user. The bot token is a full account credential — it never appears in
 *    a log or a payload, only in the Authorization header.
 *
 * Contract, aligned with [ApiErrorRecorder]:
 *  - **Never throws, never slows the caller down for long.** The POSTs are
 *    best-effort with a short timeout; a failing target is logged and dropped.
 *  - **Inert without a destination.** No fully configured target turns this
 *    into a no-op — the token-less test context must stay quiet.
 *  - **Signal over noise.** One failure per `method + path + status` is
 *    reported per [DiscordAlertConfig.dedupWindow]; repeats are counted
 *    silently and folded into the next alert. The in-game timegate statuses
 *    (429/499 by default) are never reported one by one — only as a burst
 *    once [DiscordAlertConfig.burstThreshold] of them land in one window.
 *    Whatever happens, a rolling [DiscordAlertConfig.maxPerMinute] ceiling
 *    bounds the alert decisions (each decision reaches every target).
 *  - **Never sends request or response bodies.** Unlike the Mongo log
 *    (local, 90-day retention, sensitive paths already stripped), a Discord
 *    destination's retention is out of our control — so only the call
 *    signature, status and message travel there.
 *
 * Timing decisions are made lazily, when an error arrives — no timers, no
 * sleeps; the same approach as `MongoApiErrorStore`'s lazy pruning.
 */
class DiscordAlertService(
	private val config: DiscordAlertConfig,
	private val clock: Clock = Clock.systemUTC(),
	private val client: HttpClient = defaultWebhookClient(),
) : ApiErrorRecorder, AutoCloseable {

	/** All decisions happen under this lock; the network POSTs happen outside of it. */
	private val states = HashMap<String, KeyState>()

	/** Timestamps of the alert decisions in the current rolling minute. */
	private val sentAt = ArrayDeque<Instant>()

	/** The opened DM channel, lazily resolved once and reused; null until then. */
	@Volatile
	private var dmChannelId: String? = null

	/** DM delivery needs both halves of the pair; the webhook alone is a valid target. */
	private val dmEnabled = config.botToken.isNotBlank() && config.dmUserId.isNotBlank()

	/** The alerter is inert unless at least one destination is fully configured. */
	private val hasDestination = config.webhookUrl.isNotBlank() || dmEnabled

	override suspend fun record(report: ApiErrorReport) {
		val payload = decide(report) ?: return
		runCatching { post(payload) }
			.onFailure { log.warn("Discord alert could not be sent: {}", it.message) }
	}

	override fun close() = client.close()

	/**
	 * Pure decision on the current state, synchronized: returns the JSON
	 * payload to post, or null to stay silent. Never touches the network.
	 */
	private fun decide(report: ApiErrorReport): String? = synchronized(states) {
		if (!hasDestination) return@synchronized null
		val now = clock.instant()
		val state = states.getOrPut(key(report)) { KeyState() }
		val quiet = report.statusCode in config.quietStatuses
		val payload = if (quiet) decideBurst(report, state, now) else decideUnexpected(report, state, now)
		// Silent decisions consume no rate-limit slot: the ceiling counts real posts only.
		val alert = payload ?: return@synchronized null
		if (!rateAllows(now)) return@synchronized null
		alert
	}

	/** One key per call signature; the character is part of the message, not of the key (crew-wide aggregation). */
	private fun key(report: ApiErrorReport) =
		"${report.method} ${report.path} ${report.statusCode ?: "network"}"

	/**
	 * Quiet statuses (timegate answers expected in normal play): silent until
	 * [DiscordAlertConfig.burstThreshold] of them land inside one window, then
	 * exactly one burst alert — the counter resets, so a sustained storm posts
	 * once per threshold, never per call.
	 */
	private fun decideBurst(report: ApiErrorReport, state: KeyState, now: Instant): String? {
		val windowStart = state.windowStart
		if (windowStart == null || Duration.between(windowStart, now) >= config.dedupWindow) {
			state.windowStart = now
			state.windowCount = 0
		}
		state.windowCount++
		if (state.windowCount < config.burstThreshold) return null
		state.windowCount = 0
		return alertPayload(
			report,
			title = "Game API ${report.statusCode} burst",
			color = COLOR_BURST,
			occurrenceText = "${config.burstThreshold} within ${config.dedupWindow.toMinutes()} min",
		)
	}

	/**
	 * Unexpected failures: the first one alerts immediately, repeats inside
	 * the window are only counted; the first one after the window alerts again
	 * with everything that piled up since the last alert.
	 */
	private fun decideUnexpected(report: ApiErrorReport, state: KeyState, now: Instant): String? {
		state.sinceAlert++
		val last = state.lastAlertAt
		if (last != null && Duration.between(last, now) < config.dedupWindow) return null
		val occurrences = state.sinceAlert
		state.sinceAlert = 0
		state.lastAlertAt = now
		return alertPayload(
			report,
			title = "Game API ${report.statusCode ?: "network"} error",
			color = COLOR_UNEXPECTED,
			occurrenceText = if (occurrences > 1) "$occurrences since the last alert" else null,
		)
	}

	/** Rolling one-minute ceiling across all keys: whatever bursts, the webhook gets at most `maxPerMinute` posts. */
	private fun rateAllows(now: Instant): Boolean {
		while (sentAt.isNotEmpty() && Duration.between(sentAt.peekFirst(), now) >= Duration.ofMinutes(1)) {
			sentAt.removeFirst()
		}
		if (sentAt.size >= config.maxPerMinute) {
			log.warn("Dropping a Discord alert: at the {} per-minute ceiling", config.maxPerMinute)
			return false
		}
		sentAt.addLast(now)
		return true
	}

	/** One embed, capped to Discord's limits; bodies are deliberately absent (see class doc). */
	private fun alertPayload(report: ApiErrorReport, title: String, color: Int, occurrenceText: String?): String =
		buildJsonObject {
			put("embeds", buildJsonArray {
				addJsonObject {
					put("title", title.take(MAX_EMBED_TEXT))
					put("color", color)
					put("description", description(report).take(MAX_EMBED_TEXT))
					put("timestamp", report.occurredAt.toString())
					put("fields", buildJsonArray {
						addField("Call", "${report.method} ${report.path}")
						report.character?.let { addField("Character", it) }
						report.errorCode?.let { addField("Error code", it.toString()) }
						report.exception?.let { addField("Exception", it.take(MAX_EMBED_TEXT)) }
						occurrenceText?.let { addField("Occurrences", it) }
					})
				}
			})
		}.toString()

	private fun description(report: ApiErrorReport): String = buildString {
		append(report.method).append(' ').append(report.path)
		report.message?.let { append('\n').append(it) }
	}

	private fun JsonArrayBuilder.addJsonObject(block: JsonObjectBuilder.() -> Unit) = add(buildJsonObject(block))

	private fun JsonArrayBuilder.addField(name: String, value: String) = add(buildJsonObject {
		put("name", name)
		put("value", value)
	})

	/** One alert decision reaches every configured destination, each independently best-effort. */
	private suspend fun post(payload: String) {
		if (config.webhookUrl.isNotBlank()) postToWebhook(payload)
		if (dmEnabled) postToDm(payload)
	}

	private suspend fun postToWebhook(payload: String) {
		val response: HttpResponse = client.post(config.webhookUrl) {
			setBody(TextContent(payload, ContentType.Application.Json))
		}
		if (!response.status.isSuccess()) {
			log.warn("Discord webhook answered HTTP {}", response.status.value)
		}
	}

	/**
	 * DM delivery: the DM channel is resolved once per process and reused; a
	 * rejected send drops the cache so the next alert re-opens it (token
	 * rotated, DMs closed by the user) instead of hitting a dead channel id.
	 */
	private suspend fun postToDm(payload: String) {
		val channel = dmChannelId ?: openDmChannel() ?: return
		val response: HttpResponse = client.post("$API_BASE/channels/$channel/messages") {
			header(HttpHeaders.Authorization, "Bot ${config.botToken}")
			setBody(TextContent(payload, ContentType.Application.Json))
		}
		if (response.status.isSuccess()) return
		dmChannelId = null
		log.warn("Discord DM answered HTTP {}", response.status.value)
	}

	/** Opens the DM channel with the configured user; null when Discord refuses (no shared server, DMs blocked). */
	private suspend fun openDmChannel(): String? {
		val response: HttpResponse = client.post("$API_BASE/users/@me/channels") {
			header(HttpHeaders.Authorization, "Bot ${config.botToken}")
			setBody(
				TextContent(
					buildJsonObject { put("recipient_id", config.dmUserId) }.toString(),
					ContentType.Application.Json,
				),
			)
		}
		if (!response.status.isSuccess()) {
			log.warn(
				"Discord DM channel could not be opened (HTTP {}): check that the bot shares a server with user {} and that this user allows DMs from server members",
				response.status.value,
				config.dmUserId,
			)
			return null
		}
		val opened = runCatching {
			Json.parseToJsonElement(response.bodyAsText()).jsonObject["id"]?.jsonPrimitive?.content
		}.getOrNull()
		if (opened.isNullOrBlank()) return null
		dmChannelId = opened
		return opened
	}

	/** One failure's decision state; the quiet and unexpected branches use disjoint fields of it. */
	private class KeyState {
		var windowStart: Instant? = null
		var windowCount = 0
		var sinceAlert = 0
		var lastAlertAt: Instant? = null
	}

	companion object {
		private val log = LoggerFactory.getLogger(DiscordAlertService::class.java)

		/** Discord's REST surface for the headless-bot delivery (DM channels and messages). */
		private const val API_BASE = "https://discord.com/api/v10"

		/** Discord embed colors: red for unexpected failures, orange for quiet-status bursts. */
		private const val COLOR_UNEXPECTED = 0xE74C3C
		private const val COLOR_BURST = 0xE67E22

		/** Far below every Discord limit; only a safety truncation. */
		private const val MAX_EMBED_TEXT = 500

		/** The webhook POST must never stall an API error path for long. */
		private val TIMEOUT: Duration = Duration.ofSeconds(5)

		private fun defaultWebhookClient(): HttpClient = HttpClient(CIO) {
			install(HttpTimeout) { requestTimeoutMillis = TIMEOUT.toMillis() }
		}
	}
}
