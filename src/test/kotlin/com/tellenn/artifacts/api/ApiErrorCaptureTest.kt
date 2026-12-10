package com.tellenn.artifacts.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiErrorCaptureTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun http(recorder: ApiErrorRecorder, engine: MockEngine) =
		GameApiHttp(GameApiConfig(), json, HttpClient(engine), recorder)

	@Test
	fun `an error response is recorded with its full context`() = runTest {
		val reports = mutableListOf<ApiErrorReport>()
		val engine = MockEngine {
			respond(
				"""{"error":{"code":422,"message":"Request could not be processed due to an invalid payload.","data":{"field":"items"}}}""",
				HttpStatusCode.UnprocessableEntity,
			)
		}
		val http = http(ApiErrorRecorder { reports += it }, engine)

		runCatching {
			http.get<JsonObject>("my/Kepo/action/bank/deposit/item", mapOf("page" to "2", "empty" to null))
		}

		val report = reports.single()
		assertEquals("GET", report.method)
		assertEquals("my/Kepo/action/bank/deposit/item", report.path)
		assertEquals(mapOf("page" to "2"), report.params, "blank params are dropped")
		assertEquals(422, report.statusCode)
		assertEquals(422, report.errorCode)
		assertEquals("Request could not be processed due to an invalid payload.", report.message)
		assertEquals("""{"field":"items"}""", report.errorData)
		assertEquals("Kepo", report.character, "the character is derived from the path")
		assertTrue(report.responseBody!!.contains("\"error\""), "the raw error body is kept for diagnosis")
	}

	@Test
	fun `only action paths name a character`() = runTest {
		val reports = mutableListOf<ApiErrorReport>()
		val engine = MockEngine {
			respond("""{"error":"Rate limit exceeded: 10 per 1 second"}""", HttpStatusCode.TooManyRequests)
		}
		val http = http(ApiErrorRecorder { reports += it }, engine)

		runCatching { http.get<JsonObject>("my/bank/items", mapOf("page" to "1")) }

		assertTrue(reports.isNotEmpty(), "the rate-limited attempts are recorded")
		assertTrue(reports.all { it.statusCode == 429 })
		assertNull(reports.first().character, "my/bank/... is an account path, not a character")
	}

	@Test
	fun `a successful call records nothing`() = runTest {
		val reports = mutableListOf<ApiErrorReport>()
		val engine = MockEngine { respond("""{"data":{"ok":true}}""") }
		val http = http(ApiErrorRecorder { reports += it }, engine)

		http.get<JsonObject>("maps")

		assertTrue(reports.isEmpty())
	}

	@Test
	fun `a network failure is recorded without a status`() = runTest {
		val reports = mutableListOf<ApiErrorReport>()
		val engine = MockEngine { throw IOException("connection refused") }
		val http = http(ApiErrorRecorder { reports += it }, engine)

		runCatching { http.get<JsonObject>("maps") }

		val report = reports.single()
		assertNull(report.statusCode, "no response arrived")
		assertEquals("java.io.IOException", report.exception)
		assertEquals("connection refused", report.message)
		assertTrue(report.stackTrace!!.contains("IOException"), "the stack trace is kept")
	}

	@Test
	fun `credential-bearing paths never store bodies`() = runTest {
		val reports = mutableListOf<ApiErrorReport>()
		val engine = MockEngine {
			respond(
				"""{"error":{"code":401,"message":"bad credentials"}}""",
				HttpStatusCode.Unauthorized,
			)
		}
		val http = http(ApiErrorRecorder { reports += it }, engine)

		runCatching { http.postBasicAuth<JsonObject>("token", "user", "secret") }

		val report = reports.single()
		assertEquals("token", report.path)
		assertEquals(401, report.statusCode)
		assertNull(report.requestBody, "credentials must never be stored")
		assertNull(report.responseBody, "the token endpoint's response carries the issued token")
	}
}
