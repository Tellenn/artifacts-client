package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.documentation.ItemsApi
import com.tellenn.artifacts.api.model.shared.SimpleItem
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GameApiHttpTest {

	private fun http(
		responseBody: String,
		status: HttpStatusCode = HttpStatusCode.OK,
		capture: (HttpRequestData) -> Unit = {},
	): GameApiHttp {
		val engine = MockEngine { request ->
			capture(request)
			respond(responseBody, status)
		}
		return GameApiHttp(GameApiConfig(token = "test-token"), GameApiHttp.DEFAULT_JSON, HttpClient(engine))
	}

	@Test
	fun `get unwraps the data envelope`() = runTest {
		val api = http("""{"data":{"code":"copper_ore","quantity":3}}""")
		assertEquals(SimpleItem("copper_ore", 3), api.get<SimpleItem>("anything"))
	}

	@Test
	fun `error envelope becomes a GameApiException with the parsed error`() = runTest {
		val api = http("""{"error":{"code":404,"message":"Not found."}}""", HttpStatusCode.NotFound)
		val ex = assertFailsWith<GameApiException> { api.get<SimpleItem>("items/unknown") }
		assertEquals(404, ex.statusCode)
		assertEquals(404, ex.error?.code)
		assertEquals("Not found.", ex.error?.message)
	}

	@Test
	fun `bearer token and query parameters are sent`() = runTest {
		lateinit var captured: HttpRequestData
		val api = http("""{"data":[]}""") { captured = it }

		api.get<List<SimpleItem>>("items", mapOf("page" to "2"))

		assertEquals("Bearer test-token", captured.headers["Authorization"])
		val url = captured.url.toString()
		assertTrue(url.endsWith("/items?page=2"), "unexpected url: $url")
	}

	@Test
	fun `ItemsApi maps filters and pagination onto query parameters`() = runTest {
		lateinit var captured: HttpRequestData
		val api = http(
			"""
			{"data":[{"name":"Copper Ore","code":"copper_ore","level":1,"type":"resource",
			"subtype":"ore","description":"Ore.","tradeable":true}],
			"total":1,"page":3,"size":50,"pages":1}
			""".trimIndent(),
		) { captured = it }

		val page = ItemsApi(api).getAll(name = "copper", craftSkill = null, page = 3, size = 50)

		val url = captured.url.toString()
		assertTrue(url.endsWith("/items?name=copper&page=3&size=50"), "unexpected url: $url")
		assertEquals(1, page.total)
		assertEquals("copper_ore", page.data.single().code)
	}
}
