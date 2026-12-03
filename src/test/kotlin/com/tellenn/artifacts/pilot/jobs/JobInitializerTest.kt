package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.bank.BankGoldActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.bank.Gold
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MovementService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class JobInitializerTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun bankTile(x: Int, y: Int, mapId: Int, layer: MapLayer = MapLayer.OVERWORLD) = GameMap(
		mapId = mapId,
		name = "Bank",
		skin = "bank",
		x = x,
		y = y,
		layer = layer,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-02T00:00:00Z",
		expiration = "2026-12-02T00:00:01Z",
	)

	/** A [GameApi] whose transport answers the initializer's call chain, capturing method, path and body. */
	private fun gameApi(
		character: Character,
		banks: List<GameMap>,
	): Pair<GameApi, MutableList<Triple<HttpMethod, String, String?>>> {
		val requests = mutableListOf<Triple<HttpMethod, String, String?>>()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += Triple(request.method, path, (request.body as? TextContent)?.text)

			when (path) {
				"characters/${character.name}" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(character),
					),
				)
				"maps" -> respond(
					json.encodeToString(
						DataPage.serializer(GameMap.serializer()),
						DataPage(data = banks, total = banks.size, page = 1, size = 100, pages = 1),
					),
				)
				"my/${character.name}/action/move" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(MoveActionData.serializer()),
						GameEnvelope(
							MoveActionData(
								cooldown = cooldown(),
								destination = banks.first(),
								path = emptyList(),
								character = character,
							),
						),
					),
				)
				"my/${character.name}/action/bank/deposit/item" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(BankItemActionData.serializer()),
						GameEnvelope(
							BankItemActionData(
								cooldown = cooldown(),
								items = emptyList(),
								bank = emptyList(),
								character = character,
							),
						),
					),
				)
				"my/${character.name}/action/bank/deposit/gold" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(BankGoldActionData.serializer()),
						GameEnvelope(
							BankGoldActionData(
								cooldown = cooldown(),
								bank = Gold(quantity = 0),
								character = character,
							),
						),
					),
				)
				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		return GameApi(GameApiConfig(), http) to requests
	}

	@Test
	fun `a loaded character walks to the nearest bank and deposits everything`() = runTest {
		val character = sampleCharacter(
			name = "Kepo",
			x = 5,
			y = 5,
			mapId = 1,
			gold = 200,
			inventory = listOf(InventorySlot(slot = 0, code = "copper_ore", quantity = 10)),
		)
		val banks = listOf(bankTile(x = 4, y = 5, mapId = 271), bankTile(x = 20, y = 20, mapId = 300))
		val (gameApi, requests) = gameApi(character, banks)

		val after = JobInitializer(gameApi, MovementService(gameApi, emptyWorld()), BankService(gameApi)).initialize("Kepo")

		assertEquals("Kepo", after.name)
		assertEquals(
			listOf(
				"characters/Kepo",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
				"my/Kepo/action/bank/deposit/gold",
			),
			requests.map { it.second },
			"the call chain must be: fetch, find bank, move, deposit items, deposit gold — " +
				"the deposit responses carry the refreshed character, no extra fetch needed",
		)

		val bodies = requests.associate { it.second to it.third }
		assertEquals("""{"x":4,"y":5}""", bodies["my/Kepo/action/move"], "same-layer move carries no map_id")
		assertEquals("""[{"code":"copper_ore","quantity":10}]""", bodies["my/Kepo/action/bank/deposit/item"])
		assertEquals("""{"quantity":200}""", bodies["my/Kepo/action/bank/deposit/gold"])
	}

	@Test
	fun `a character already parked at the bank with nothing to deposit only refreshes`() = runTest {
		val bank = bankTile(x = 4, y = 5, mapId = 271)
		val character = sampleCharacter(name = "Kepo", x = 4, y = 5, mapId = 271, gold = 0)
		val (gameApi, requests) = gameApi(character, listOf(bank))

		val after = JobInitializer(gameApi, MovementService(gameApi, emptyWorld()), BankService(gameApi)).initialize("Kepo")

		assertEquals("Kepo", after.name)
		assertEquals(
			listOf("characters/Kepo", "maps"),
			requests.map { it.second },
			"no move and no deposits should happen — the snapshot as fetched is the refreshed state",
		)
	}
}
