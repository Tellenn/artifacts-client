package com.tellenn.artifacts.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException

/** Every game API response is wrapped in `{data, error?}`. */
@PublishedApi
@Serializable
internal data class GameEnvelope<T>(
	val data: T? = null,
	val error: GameError? = null,
)

/**
 * Common base for both API layers: owns the HTTP transport, auth, JSON and the
 * envelope/error unwrapping so no API class ever deals with raw HTTP.
 *
 * The two layers sit on top of it:
 *  - [ActionApiBase]: per-character time-gated actions.
 *  - [DocumentationApiBase]: free (non-gated) reads and other calls.
 */
class GameApiHttp(
	private val config: GameApiConfig,
	@PublishedApi internal val json: Json = DEFAULT_JSON,
	@PublishedApi internal val client: HttpClient = defaultClient(config),
	@PublishedApi internal val errorRecorder: ApiErrorRecorder = ApiErrorRecorder.NONE,
	private val metrics: ApiCallMetrics = ApiCallMetrics.NONE,
	/** The clock every wait is measured on; [MetaApi.server] keeps it aligned to the game server. */
	internal val clock: ServerClock = ServerClock(),
	private val pacer: RateLimitPacer = RateLimitPacer(clock),
	/** The shared allowance snapshot the header indicator reads (roadmap #24). */
	private val tracker: RateLimitTracker = RateLimitTracker(),
	@PublishedApi
	internal val actionOutcomes: ActionOutcomeListener = ActionOutcomeListener.NONE,
) : AutoCloseable {

	suspend inline fun <reified T> get(path: String, params: Map<String, String?> = emptyMap()): T =
		call(HttpMethod.Get, path, params, null)

	/**
	 * Decodes the body directly, without the `{data}` envelope unwrap.
	 * Paged endpoints return the page object itself, whose `data` field is the list.
	 */
	suspend inline fun <reified T> getDirect(path: String, params: Map<String, String?> = emptyMap()): T {
		val response = executeOrRecord(HttpMethod.Get, path, params, null)
		val text = response.bodyAsText()
		if (!response.status.isSuccess()) {
			val error = decodeError(text)
			recordFailure(HttpMethod.Get, path, params, null, response.status.value, text, error, null)
			throw GameApiException(response.status.value, error)
		}
		return json.decodeFromString(serializer<T>(), text)
	}

	suspend inline fun <reified T> post(path: String, body: String? = null, params: Map<String, String?> = emptyMap()): T =
		call(HttpMethod.Post, path, params, body)

	/**
	 * Envelope-wrapped POST with HTTP Basic auth — only `POST /token` uses this
	 * (account credentials instead of the account token).
	 */
	suspend inline fun <reified T> postBasicAuth(path: String, username: String, password: String): T {
		val credentials = Base64.getEncoder().encodeToString("$username:$password".toByteArray())
		return call(HttpMethod.Post, path, emptyMap(), null, "Basic $credentials")
	}

	/** Serializes a request object; API classes pass the result to [post]. */
	@PublishedApi
	internal inline fun <reified T> encode(value: T): String = json.encodeToString(value)

	suspend inline fun <reified T> call(
		method: HttpMethod,
		path: String,
		params: Map<String, String?>,
		body: String?,
		authorization: String? = null,
	): T {
		val response = executeOrRecord(method, path, params, body, authorization)
		val text = response.bodyAsText()
		if (!response.status.isSuccess()) {
			val error = decodeError(text)
			recordFailure(method, path, params, body, response.status.value, text, error, null)
			throw GameApiException(response.status.value, error)
		}
		val envelope = json.decodeFromString(GameEnvelope.serializer(serializer<T>()), text)
		if (method == HttpMethod.Post && path.startsWith("my/") && path.contains("/action/")) {
			actionOutcomes.onAction(text)
		}
		return envelope.data ?: run {
			val error = envelope.error ?: GameError(response.status.value, "Malformed response payload")
			recordFailure(method, path, params, body, response.status.value, text, error, null)
			throw GameApiException(response.status.value, error)
		}
	}

	@PublishedApi
	internal suspend fun execute(
		method: HttpMethod,
		path: String,
		params: Map<String, String?>,
		body: String?,
		authorization: String? = null,
	): HttpResponse =
		client.request(buildUrl(path, params)) {
			this.method = method
			header(HttpHeaders.Authorization, authorization ?: "Bearer ${config.token}")
			header(HttpHeaders.Accept, ContentType.Application.Json.toString())
			if (body != null) setBody(TextContent(body, ContentType.Application.Json))
		}

	/**
	 * [execute], behind the shared rate-limit gate and recording transport
	 * failures first: a thrown network error is an API error too (no response,
	 * hence no status). Coroutine cancellation is not an API failure and is
	 * never recorded.
	 *
	 * A 429 parks every caller until the window resets (header-driven, see
	 * [RateLimitPacer]), then the call retries up to
	 * [GameApiConfig.rateLimitRetries] times before failing. Each rate-limited
	 * attempt is recorded as an API error.
	 */
	@PublishedApi
	internal suspend fun executeOrRecord(
		method: HttpMethod,
		path: String,
		params: Map<String, String?>,
		body: String?,
		authorization: String? = null,
	): HttpResponse {
		var attempt = 0
		while (true) {
			pacer.await()
			val startedAt = System.nanoTime()
			val response = try {
				execute(method, path, params, body, authorization)
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				metrics.record(method.value, routeOf(path), "network", elapsedSince(startedAt))
				recordFailure(method, path, params, body, statusCode = null, responseText = null, error = null, failure = failure)
				throw failure
			}
			metrics.record(
				method.value,
				routeOf(path),
				when {
					response.status.value == RATE_LIMIT_STATUS -> "rate_limited"
					response.status.isSuccess() -> "success"
					else -> "error"
				},
				elapsedSince(startedAt),
			)
			// The header indicator sees every response for free, 429s included.
			tracker.observe(response.headers, clock.instant())
			if (response.status.value != RATE_LIMIT_STATUS) {
				// Proactive pacing: an exhausted window header parks everyone until reset.
				pacer.paceFrom(response.headers, config.rateLimitMaxWait)
				return response
			}
			val text = response.bodyAsText()
			val error = decodeError(text)
			val wait = pacer.waitFor(response.headers, backoff(attempt), config.rateLimitMaxWait)
			// Every rate-limited attempt is an API error: record each one, not just the first.
			recordFailure(method, path, params, body, RATE_LIMIT_STATUS, text, error, null)
			pacer.pause(wait)
			if (attempt >= config.rateLimitRetries) {
				log.warn("Rate limited on {} {}: retries exhausted, failing after the shared wait.", method.value, path)
				throw GameApiException(RATE_LIMIT_STATUS, error)
			}
			attempt += 1
			log.warn(
				"Rate limited on {} {}: waiting {} before retry {}/{}.",
				method.value, path, wait, attempt, config.rateLimitRetries,
			)
		}
	}

	/** Wall-clock duration of one HTTP attempt, for the call metrics. */
	private fun elapsedSince(startedAt: Long): Duration = Duration.ofNanos(System.nanoTime() - startedAt)

	/** Exponential fallback when the server sends no rate-limit information: 1s, 2s, 4s… capped. */
	private fun backoff(attempt: Int): Duration =
		Duration.ofSeconds(1L shl attempt.coerceAtMost(5)).coerceAtMost(MAX_BACKOFF)

	/**
	 * Stores everything about a failed call through [errorRecorder] (no-op by
	 * default). Never stores the Authorization header, and drops bodies for
	 * credential-bearing paths (token/account admin) since they can echo secrets.
	 */
	@PublishedApi
	internal suspend fun recordFailure(
		method: HttpMethod,
		path: String,
		params: Map<String, String?>,
		body: String?,
		statusCode: Int?,
		responseText: String?,
		error: GameError?,
		failure: Throwable?,
	) {
		if (errorRecorder === ApiErrorRecorder.NONE) return
		val sensitive = isSensitivePath(path)
		val report = ApiErrorReport(
			occurredAt = Instant.now(),
			method = method.value,
			path = path,
			params = params.filterValues { !it.isNullOrEmpty() }.mapValues { it.value.orEmpty() },
			statusCode = statusCode,
			errorCode = error?.code,
			message = error?.message ?: failure?.message,
			errorData = error?.data?.takeIf { it.isNotEmpty() }?.let { JsonObject(it).toString() }?.take(MAX_STORED_CHARS),
			requestBody = body?.takeUnless { sensitive }?.take(MAX_STORED_CHARS),
			responseBody = responseText?.takeUnless { sensitive }?.take(MAX_STORED_CHARS),
			character = CHARACTER_PATH.find(path)?.groupValues?.get(1),
			exception = failure?.javaClass?.name,
			stackTrace = failure?.stackTraceToString()?.take(MAX_STORED_STACK),
		)
		runCatching { errorRecorder.record(report) }
			.onFailure { log.warn("API error could not be recorded: {}", it.message) }
	}

	/** Paths whose bodies may carry credentials or issued tokens: never stored. */
	private fun isSensitivePath(path: String): Boolean =
		path == "token" || path.startsWith("accounts/") ||
			path.contains("change_password") || path.contains("change_email")

	@PublishedApi
	internal fun decodeError(text: String): GameError? = runCatching {
		json.decodeFromString(GameEnvelope.serializer(JsonObject.serializer()), text).error
	}.getOrNull()

	@PublishedApi
	internal fun buildUrl(path: String, params: Map<String, String?>): String =
		URLBuilder(config.baseUrl.trimEnd('/')).apply {
			pathSegments = path.trimStart('/').split('/')
			params.forEach { (name, value) ->
				if (!value.isNullOrEmpty()) parameters.append(name, value)
			}
		}.buildString()

	override fun close() = client.close()

	companion object {
		private val log = LoggerFactory.getLogger(GameApiHttp::class.java)

		private const val MAX_STORED_CHARS = 8192
		private const val MAX_STORED_STACK = 8192

		/** The game's "too many requests" status (rate limit exceeded). */
		const val RATE_LIMIT_STATUS = 429

		/** Ceiling for the header-less exponential backoff. */
		val MAX_BACKOFF: Duration = Duration.ofSeconds(30)
		private val CHARACTER_PATH = Regex("^my/([^/]+)/action/")

		/** Second segment of `my/...` paths that are fixed words, not character names. */
		private val MY_LITERALS = setOf("bank", "characters", "details", "logs", "pending_items", "rates")

		/**
		 * Low-cardinality route label for the call metrics: the first path
		 * segment, with `my/{character}/action/...` folded to `action/...`
		 * (character names, item codes and ids are dynamic and must not become
		 * metric tags).
		 */
		internal fun routeOf(path: String): String {
			val segments = path.trim('/').split('/').filter { it.isNotBlank() }
			if (segments.isEmpty()) return "meta"
			if (segments[0] != "my") return segments[0]
			if (segments.size >= 3 && segments[2] == "action") return segments.drop(2).joinToString("/")
			val second = segments.getOrNull(1) ?: return "my"
			return if (second in MY_LITERALS) "my/$second" else "my/" + (segments.getOrNull(2) ?: second)
		}

		val DEFAULT_JSON: Json = Json {
			ignoreUnknownKeys = true
			explicitNulls = false
			encodeDefaults = false
			coerceInputValues = true
		}

		fun defaultClient(config: GameApiConfig): HttpClient = HttpClient(CIO) {
			expectSuccess = false
		}
	}
}
