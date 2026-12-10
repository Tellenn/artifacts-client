package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CrafterBenchmarkTest {

	private val json = GameApiHttp.DEFAULT_JSON

	@Test
	fun `the benchmark is the crafter's lowest crafting level`() = runTest {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when (path) {
				"characters/Renoir" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(
							sampleCharacter(name = "Renoir").copy(
								weaponcraftingLevel = 15,
								gearcraftingLevel = 10,
								jewelrycraftingLevel = 5,
							),
						),
					),
				)

				else -> error("unexpected path: $path")
			}
		}
		val gameApi = GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))

		assertEquals(5, CrafterBenchmark(gameApi).lowestCraftingLevel(), "the bottleneck is the lowest skill")
	}
}
