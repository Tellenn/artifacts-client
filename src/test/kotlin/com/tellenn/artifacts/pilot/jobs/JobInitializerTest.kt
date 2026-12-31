package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.EquipActionData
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
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.EquipmentService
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
		var current = character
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
				"my/${character.name}/action/unequip" -> {
					current = current.copy(
						weaponSlot = "",
						inventory = current.inventory +
							InventorySlot(slot = current.inventory.size, code = current.weaponSlot, quantity = 1),
					)
					respond(
						json.encodeToString(
							GameEnvelope.serializer(EquipActionData.serializer()),
							GameEnvelope(EquipActionData(cooldown = cooldown(), items = emptyList(), character = current)),
						),
					)
				}
				"my/${character.name}/action/move" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(MoveActionData.serializer()),
						GameEnvelope(
							MoveActionData(
								cooldown = cooldown(),
								destination = banks.first(),
								path = emptyList(),
								character = current,
							),
						),
					),
				)
				"my/${character.name}/action/bank/deposit/item" -> {
					// The game empties the deposited slots: keep the mock faithful.
					current = current.copy(inventory = emptyList())
					respond(
						json.encodeToString(
							GameEnvelope.serializer(BankItemActionData.serializer()),
							GameEnvelope(
								BankItemActionData(
									cooldown = cooldown(),
									items = emptyList(),
									bank = emptyList(),
									character = current,
								),
							),
						),
					)
				}
				"my/${character.name}/action/bank/deposit/gold" -> {
					current = current.copy(gold = 0)
					respond(
						json.encodeToString(
							GameEnvelope.serializer(BankGoldActionData.serializer()),
							GameEnvelope(
								BankGoldActionData(
									cooldown = cooldown(),
									bank = Gold(quantity = 0),
									character = current,
								),
							),
						),
					)
				}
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

		val after = JobInitializer(gameApi, MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)).initialize("Kepo")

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
		assertEquals("""{"x":4,"y":5,"map_id":271}""", bodies["my/Kepo/action/move"], "a move always pins the destination map id")
		assertEquals("""[{"code":"copper_ore","quantity":10}]""", bodies["my/Kepo/action/bank/deposit/item"])
		assertEquals("""{"quantity":200}""", bodies["my/Kepo/action/bank/deposit/gold"])
	}

	@Test
	fun `a character already parked at the bank with nothing to deposit only refreshes`() = runTest {
		val bank = bankTile(x = 4, y = 5, mapId = 271)
		val character = sampleCharacter(name = "Kepo", x = 4, y = 5, mapId = 271, gold = 0)
		val (gameApi, requests) = gameApi(character, listOf(bank))

		val after = JobInitializer(gameApi, MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)).initialize("Kepo")

		assertEquals("Kepo", after.name)
		assertEquals(
			listOf("characters/Kepo", "maps"),
			requests.map { it.second },
			"no move and no deposits should happen — the snapshot as fetched is the refreshed state",
		)
	}

	@Test
	fun `a non-fighter unequips the creation-only starter stick and banks it`() = runTest {
		val bank = bankTile(x = 4, y = 5, mapId = 271)
		val character = sampleCharacter(name = "Kepo", x = 4, y = 5, mapId = 271, weaponSlot = "wooden_stick")
		val (gameApi, requests) = gameApi(character, listOf(bank))

		JobInitializer(gameApi, MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)).initialize("Kepo")

		assertEquals(
			listOf(
				"characters/Kepo",
				"maps",
				"my/Kepo/action/unequip",
				"my/Kepo/action/bank/deposit/item",
			),
			requests.map { it.second },
			"the stick must be unequipped into the inventory, then banked with everything else",
		)
		val bodies = requests.associate { it.second to it.third }
		assertEquals("""[{"slot":"weapon"}]""", bodies["my/Kepo/action/unequip"])
		assertEquals("""[{"code":"wooden_stick","quantity":1}]""", bodies["my/Kepo/action/bank/deposit/item"])
	}

	@Test
	fun `a full inventory is banked before the starter stick is unequipped`() = runTest {
		val bank = bankTile(x = 4, y = 5, mapId = 271)
		// The live 497: a full bag rejects the unequip, so the deposit must come first.
		val fullBag = (0 until 20).map { InventorySlot(slot = it, code = "ash_wood", quantity = 1) }
		val character = sampleCharacter(
			name = "Kepo",
			x = 4,
			y = 5,
			mapId = 271,
			weaponSlot = "wooden_stick",
			inventory = fullBag,
		).copy(inventoryMaxItems = 20)
		val (gameApi, requests) = gameApi(character, listOf(bank))

		JobInitializer(gameApi, MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)).initialize("Kepo")

		assertEquals(
			listOf(
				"characters/Kepo",
				"maps",
				"my/Kepo/action/bank/deposit/item", // free the bag first…
				"my/Kepo/action/unequip",           // …so the stick has a slot…
				"my/Kepo/action/bank/deposit/item", // …and is banked too
			),
			requests.map { it.second },
			"a full inventory must never make the boot's normalize fail with 497",
		)
		assertEquals("""[{"code":"wooden_stick","quantity":1}]""", requests.last().third)
	}

	@Test
	fun `the fighter keeps the starter stick`() = runTest {
		val bank = bankTile(x = 4, y = 5, mapId = 271)
		val character = sampleCharacter(name = "Cloud", x = 4, y = 5, mapId = 271, weaponSlot = "wooden_stick")
		val (gameApi, requests) = gameApi(character, listOf(bank))

		JobInitializer(gameApi, MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)).initialize("Cloud")

		assertEquals(
			listOf("characters/Cloud", "maps"),
			requests.map { it.second },
			"the fighter fights with the stick — no unequip, no deposit",
		)
	}

	@Test
	fun `a non-fighter with real gear keeps it`() = runTest {
		val bank = bankTile(x = 4, y = 5, mapId = 271)
		val character = sampleCharacter(name = "Kepo", x = 4, y = 5, mapId = 271, weaponSlot = "copper_dagger")
		val (gameApi, requests) = gameApi(character, listOf(bank))

		JobInitializer(gameApi, MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)).initialize("Kepo")

		assertEquals(
			listOf("characters/Kepo", "maps"),
			requests.map { it.second },
			"only the starter stick is stripped, never a real weapon",
		)
	}
}
