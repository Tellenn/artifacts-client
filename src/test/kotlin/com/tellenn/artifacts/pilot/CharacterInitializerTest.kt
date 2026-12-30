package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CharacterInitializerTest {

	private val json = GameApiHttp.DEFAULT_JSON

	/** A [GameApi] backed by a mock transport, plus the captured (path, body) pairs. */
	private fun gameApi(existingNames: List<String>): Pair<GameApi, MutableList<Pair<String, String?>>> {
		val requests = mutableListOf<Pair<String, String?>>()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path to (request.body as? TextContent)?.text
			when (path) {
				"my/characters" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(ListSerializer(Character.serializer())),
						GameEnvelope(existingNames.map { sampleCharacter(it) }),
					),
				)
				"characters/create" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(sampleCharacter("created")),
					),
				)
				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		return GameApi(GameApiConfig(), http) to requests
	}

	@Test
	fun `roster constants are sane`() {
		assertEquals(5, CharacterRoster.all.size)
		assertEquals(5, CharacterRoster.all.map { it.name }.toSet().size, "names must be unique")
		assertEquals(5, CharacterRoster.all.map { it.role }.toSet().size, "roles must be unique")
		assertEquals(5, CharacterRoster.all.map { it.skin }.toSet().size, "skins must be unique")
		CharacterRoster.all.forEach {
			assertTrue(
				it.name.matches(Regex("^[a-zA-Z0-9_-]{3,12}$")),
				"'${it.name}' must satisfy the game's character name constraints",
			)
		}
		assertEquals(CharacterRole.WOODWORKER, CharacterRoster.KEPO.role)
		assertEquals(CharacterRole.CRAFTER, CharacterRoster.RENOIR.role)
		assertEquals(CharacterRole.FIGHTER, CharacterRoster.CLOUD.role)
		assertEquals(CharacterRole.ALCHEMIST_COOK, CharacterRoster.AERITH.role)
		assertEquals(CharacterRole.MINER, CharacterRoster.TELLENN.role)
	}

	@Test
	fun `creates only the roster characters that do not exist`() = runTest {
		val (gameApi, requests) = gameApi(existingNames = listOf("Kepo", "Cloud", "Aerith", "Tellenn"))

		val state = CharacterInitializer(gameApi).ensureRoster()

		assertEquals(listOf("Renoir"), state.created.map { it.name })
		assertEquals(4, state.present.size)
		val creates = requests.filter { it.first == "characters/create" }
		assertEquals(1, creates.size, "only the missing character must be created, got: $creates")
		assertEquals("""{"name":"Renoir","skin":"necromancer"}""", creates.single().second)
	}

	@Test
	fun `creates nothing when the roster is already complete`() = runTest {
		val (gameApi, requests) = gameApi(existingNames = CharacterRoster.all.map { it.name })

		val state = CharacterInitializer(gameApi).ensureRoster()

		assertTrue(state.complete, "nothing should have been created")
		assertEquals(5, state.present.size)
		assertTrue(requests.none { it.first == "characters/create" }, "no create call expected")
	}
}
