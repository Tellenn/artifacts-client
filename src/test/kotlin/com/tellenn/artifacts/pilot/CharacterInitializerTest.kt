package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.MapLayer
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

	/** A minimal valid Character payload for the mock responses. */
	private fun character(name: String) = Character(
		name = name,
		account = "tellenn",
		skin = "men",
		level = 1,
		xp = 0,
		maxXp = 100,
		gold = 0,
		speed = 8,
		miningLevel = 1, miningXp = 0, miningMaxXp = 100,
		woodcuttingLevel = 1, woodcuttingXp = 0, woodcuttingMaxXp = 100,
		fishingLevel = 1, fishingXp = 0, fishingMaxXp = 100,
		weaponcraftingLevel = 1, weaponcraftingXp = 0, weaponcraftingMaxXp = 100,
		gearcraftingLevel = 1, gearcraftingXp = 0, gearcraftingMaxXp = 100,
		jewelrycraftingLevel = 1, jewelrycraftingXp = 0, jewelrycraftingMaxXp = 100,
		cookingLevel = 1, cookingXp = 0, cookingMaxXp = 100,
		alchemyLevel = 1, alchemyXp = 0, alchemyMaxXp = 100,
		hp = 100, maxHp = 100, haste = 0, criticalStrike = 0, wisdom = 0, prospecting = 0, initiative = 0, threat = 0,
		attackFire = 0, attackEarth = 0, attackWater = 0, attackAir = 0,
		dmg = 0, dmgFire = 0, dmgEarth = 0, dmgWater = 0, dmgAir = 0,
		resFire = 0, resEarth = 0, resWater = 0, resAir = 0,
		x = 0, y = 0, layer = MapLayer.OVERWORLD, mapId = 1, cooldown = 0,
		weaponSlot = "", runeSlot = "", shieldSlot = "", helmetSlot = "", bodyArmorSlot = "",
		legArmorSlot = "", bootsSlot = "", ring1Slot = "", ring2Slot = "", amuletSlot = "",
		artifact1Slot = "", artifact2Slot = "", artifact3Slot = "",
		utility1Slot = "", utility1SlotQuantity = 0, utility2Slot = "", utility2SlotQuantity = 0,
		bagSlot = "",
		task = "", taskType = "", taskProgress = 0, taskTotal = 0,
		inventoryMaxItems = 20,
	)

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
						GameEnvelope(existingNames.map { character(it) }),
					),
				)
				"characters/create" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(character("created")),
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
		assertEquals(CharacterRole.MINER, CharacterRoster.GUSTAVE.role)
	}

	@Test
	fun `creates only the roster characters that do not exist`() = runTest {
		val (gameApi, requests) = gameApi(existingNames = listOf("Kepo", "Cloud", "Aerith", "Gustave"))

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
