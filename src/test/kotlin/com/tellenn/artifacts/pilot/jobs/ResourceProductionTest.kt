package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.SkillActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.Drop
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.shared.SkillDetails
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.GatheringService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourceProductionTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val capacity = 2

	private val ashTree = tile(2, 0, 2, "Ash tree", "ash_tree")
	private val workshop = tile(10, 0, 3, "Woodcutting workshop", "workshop")
	private val bank = tile(4, 5, 271, "Bank", "bank")

	private val ashPlank = Item(
		name = "Ash Plank",
		code = "ash_plank",
		level = 1,
		type = "resource",
		subtype = "plank",
		description = "A scripted product.",
		tradeable = true,
		craft = Craft(skill = CraftSkill.WOODCUTTING, level = 1, items = listOf(SimpleItem("ash_wood", 1))),
	)

	private val ashTreeResource = Resource(
		name = "Ash Tree",
		code = "ash_tree",
		skill = GatheringSkill.WOODCUTTING,
		level = 1,
		drops = listOf(DropRate(code = "ash_wood", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	/**
	 * The scripted game with REAL state: the bank grows with every deposit,
	 * so the chunk progress counting sees its own work land.
	 */
	private fun script(initialBank: Map<String, Int> = emptyMap()): Triple<ResourceProduction, InterCharacterBus, MutableList<String>> {
		val requests = mutableListOf<String>()
		val bankStock = initialBank.toMutableMap()
		var harvested = 0
		var carrying: List<InventorySlot> = emptyList()
		val bus = InterCharacterBus()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path
			when {
				path == "characters/Kepo" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(kepo(emptyList())),
					),
				)

				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(
							data = bankStock.entries.map { SimpleItem(it.key, it.value) },
							total = bankStock.size,
							page = 1,
							size = 100,
							pages = 1,
						),
					),
				)

				path == "resources" -> {
					val drop = request.url.parameters["drop"]
					val matching = listOf(ashTreeResource).filter { resource ->
						drop == null || resource.drops.any { it.code == drop }
					}
					respond(
						json.encodeToString(
							DataPage.serializer(Resource.serializer()),
							DataPage(data = matching, total = matching.size, page = 1, size = 1, pages = 1),
						),
					)
				}

				path == "items/ash_plank" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Item.serializer()),
						GameEnvelope(ashPlank),
					),
				)

				path == "maps" -> when {
					request.url.parameters["content_code"] == "ash_tree" -> respond(page(ashTree))
					request.url.parameters["content_type"] == "workshop" -> respond(page(workshop))
					request.url.parameters["content_type"] == "bank" -> respond(page(bank))
					else -> error("unexpected maps query: ${request.url.parameters}")
				}

				path == "my/Kepo/action/move" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(MoveActionData.serializer()),
						GameEnvelope(
							MoveActionData(cooldown(), destination = ashTree, path = emptyList(), character = kepo(carrying)),
						),
					),
				)

				path == "my/Kepo/action/gathering" -> {
					harvested++
					carrying = (0 until harvested).map { InventorySlot(slot = it, code = "ash_wood", quantity = 1) }
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = cooldown(),
									details = SkillDetails(xp = 1, items = listOf(Drop(code = "ash_wood", quantity = 1))),
									character = kepo(carrying),
								),
							),
						),
					)
				}

				path == "my/Kepo/action/crafting" -> {
					carrying = listOf(InventorySlot(slot = 0, code = "ash_plank", quantity = harvested))
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = cooldown(),
									details = SkillDetails(xp = 1, items = listOf(Drop(code = "ash_plank", quantity = 1))),
									character = kepo(carrying),
								),
							),
						),
					)
				}

				path == "my/Kepo/action/bank/deposit/item" -> {
					json.decodeFromString(ListSerializer(SimpleItem.serializer()), body!!)
						.forEach { deposited -> bankStock.merge(deposited.code, deposited.quantity, Int::plus) }
					carrying = emptyList()
					respond(
						json.encodeToString(
							GameEnvelope.serializer(BankItemActionData.serializer()),
							GameEnvelope(
								BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = kepo(emptyList())),
							),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val movement = MovementService(gameApi, emptyWorld())
		val bankService = BankService(gameApi)
		val production = ProductionService(
			movement,
			GatheringService(gameApi),
			bankService,
			CraftService(gameApi),
		)
		val resourceProduction = ResourceProduction(
			gameApi,
			movement,
			production,
			TaskGearService(gameApi, movement, bankService, EquipmentService(gameApi)),
			MaterialCostEstimator(gameApi),
			bus,
			bankService,
		)
		return Triple(resourceProduction, bus, requests)
	}

	private val defaultSpec = ResourceProduction.Spec(resource = "ash_tree", product = "ash_plank")

	@Test
	fun `a claimed chunk is locked and worked one bag at a time`() = runTest {
		val (production, bus, requests) = script()
		bus.queueWork("Kepo", "Renoir", "ash_plank", 5)

		production.pass("Kepo", defaultSpec)

		assertEquals(
			listOf(
				"characters/Kepo",
				"my/bank/items", // the equip re-check
				"my/bank/items", // the banked-units count, before the work
				// the claim's spec is the default one — the requested item IS this gatherer's product
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"items/ash_plank",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/crafting",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
				"my/bank/items", // the banked-units count, after the work
			),
			requests,
		)
		val locked = bus.lockedBy("Kepo")
		assertEquals(ChunkState.LOCKED, locked?.state, "the lock persists after the pass")
		assertEquals(2, locked?.banked, "one bag (2 slots) banked toward the 5-unit chunk")
	}

	@Test
	fun `a chunk spans passes and completes when its quantity is banked`() = runTest {
		val (production, bus, requests) = script()
		bus.queueWork("Kepo", "Renoir", "ash_plank", 4)

		production.pass("Kepo", defaultSpec)
		assertEquals(2, bus.lockedBy("Kepo")?.banked)

		production.pass("Kepo", defaultSpec)

		assertNull(bus.lockedBy("Kepo"), "4 units banked over two bags — the chunk completed and released")
		assertEquals(emptyList(), bus.queue())
		assertEquals(2, requests.count { it == "my/Kepo/action/crafting" }, "one craft per bag-pass")
	}

	@Test
	fun `an unservable chunk is dropped and answered with the default pass`() = runTest {
		val (production, bus, requests) = script()
		bus.queueWork("Kepo", "Renoir", "chicken_wing", 2)

		production.pass("Kepo", defaultSpec)

		assertEquals(
			listOf(
				"characters/Kepo",
				"my/bank/items", // the equip re-check
				"resources", // the chicken wing is not a gatherable drop…
				// …logged, dropped, and the pass falls back to the default
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"items/ash_plank",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/crafting",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
			),
			requests,
			"the chunk is one-shot either way — the next pass finds nothing to claim",
		)
		assertEquals(emptyList(), bus.queue())
	}

	// --- fixtures ---

	private fun kepo(inventory: List<InventorySlot>) =
		sampleCharacter(name = "Kepo", inventory = inventory).copy(inventoryMaxItems = capacity)

	private fun tile(x: Int, y: Int, mapId: Int, name: String, skin: String) = GameMap(
		mapId = mapId,
		name = name,
		skin = skin,
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun page(tile: GameMap) = json.encodeToString(
		DataPage.serializer(GameMap.serializer()),
		DataPage(data = listOf(tile), total = 1, page = 1, size = 100, pages = 1),
	)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-07T00:00:00Z",
		expiration = "2026-12-07T00:00:01Z",
	)
}
