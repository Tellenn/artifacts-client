package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.documentation.CharactersApi
import com.tellenn.artifacts.api.documentation.ItemsApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.support.sampleCharacter
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GameApiHttpTest {

	private fun http(
		responseBody: String,
		status: HttpStatusCode = HttpStatusCode.OK,
		metrics: ApiCallMetrics = ApiCallMetrics.NONE,
		actionOutcomes: ActionOutcomeListener = ActionOutcomeListener.NONE,
		capture: (HttpRequestData) -> Unit = {},
	): GameApiHttp {
		val engine = MockEngine { request ->
			capture(request)
			respond(responseBody, status)
		}
		return GameApiHttp(
			GameApiConfig(token = "test-token"),
			GameApiHttp.DEFAULT_JSON,
			HttpClient(engine),
			metrics = metrics,
			actionOutcomes = actionOutcomes,
		)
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
	fun `a successful call records its method, outcome and latency`() = runTest {
		val registry = SimpleMeterRegistry()
		val api = http("""{"data":{"code":"copper_ore","quantity":3}}""", metrics = ArtifactsClientMetrics(registry))

		api.get<SimpleItem>("items/copper_ore")

		val timer = registry.get("artifacts.client.api.calls").tag("method", "GET").tag("route", "items").tag("outcome", "success").timer()
		assertEquals(1, timer.count())
	}

	@Test
	fun `a failed call records the error outcome`() = runTest {
		val registry = SimpleMeterRegistry()
		val api = http(
			"""{"error":{"code":404,"message":"Not found."}}""",
			HttpStatusCode.NotFound,
			metrics = ArtifactsClientMetrics(registry),
		)

		assertFailsWith<GameApiException> { api.get<SimpleItem>("items/unknown") }

		assertEquals(1, registry.get("artifacts.client.api.calls").tag("method", "GET").tag("route", "items").tag("outcome", "error").timer().count())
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

	@Test
	fun `route labels fold dynamic path segments`() {
		assertEquals("meta", GameApiHttp.routeOf(""))
		assertEquals("characters", GameApiHttp.routeOf("characters/Renoir"))
		assertEquals("items", GameApiHttp.routeOf("items/wooden_stick"))
		assertEquals("action/gathering", GameApiHttp.routeOf("my/Kepo/action/gathering"))
		assertEquals("action/bank/deposit/item", GameApiHttp.routeOf("my/Renoir/action/bank/deposit/item"))
		assertEquals("my/pending_items", GameApiHttp.routeOf("my/pending_items"))
		assertEquals("my/offerings", GameApiHttp.routeOf("my/Renoir/offerings"))
	}

	@Test
	fun `only action posts notify the outcome listener`() = runTest {
		val seen = mutableListOf<String>()
		val api = http("""{"data":{"code":"copper_ore","quantity":3}}""", actionOutcomes = { seen += it })

		api.get<SimpleItem>("items/copper_ore")
		assertTrue(seen.isEmpty(), "reference reads are not action outcomes")

		api.post<SimpleItem>("my/Renoir/action/rest", null)
		assertEquals(1, seen.size)
	}

	private class FakeSnapshots : CharacterSnapshots {
		private val known = mutableMapOf<String, Character>()
		override fun get(name: String): Character? = known[name]
		override fun put(character: Character) {
			known[character.name] = character
		}

		override fun onAction(responseText: String) = Unit
	}

	@Test
	fun `character reads are served from the snapshot once known`() = runTest {
		val renoir = sampleCharacter("Renoir")
		var calls = 0
		val api = http(
			GameApiHttp.DEFAULT_JSON.encodeToString(GameEnvelope.serializer(Character.serializer()), GameEnvelope(renoir)),
			capture = { calls++ },
		)
		val characters = CharactersApi(api, FakeSnapshots())

		assertEquals(renoir, characters.get("Renoir"))
		assertEquals(renoir, characters.get("Renoir"))
		assertEquals(1, calls, "the second read must come from the snapshot")
	}
}
