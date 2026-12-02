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
import java.util.Base64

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
) : AutoCloseable {

	suspend inline fun <reified T> get(path: String, params: Map<String, String?> = emptyMap()): T =
		call(HttpMethod.Get, path, params, null)

	/**
	 * Decodes the body directly, without the `{data}` envelope unwrap.
	 * Paged endpoints return the page object itself, whose `data` field is the list.
	 */
	suspend inline fun <reified T> getDirect(path: String, params: Map<String, String?> = emptyMap()): T {
		val response = execute(HttpMethod.Get, path, params, null)
		val text = response.bodyAsText()
		if (!response.status.isSuccess()) {
			throw GameApiException(response.status.value, decodeError(text))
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
		val response = execute(method, path, params, body, authorization)
		val text = response.bodyAsText()
		if (!response.status.isSuccess()) {
			throw GameApiException(response.status.value, decodeError(text))
		}
		val envelope = json.decodeFromString(GameEnvelope.serializer(serializer<T>()), text)
		return envelope.data ?: throw GameApiException(
			response.status.value,
			envelope.error ?: GameError(response.status.value, "Malformed response payload"),
		)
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
