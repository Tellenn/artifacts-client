package com.tellenn.artifacts.services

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
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.Drop
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.shared.SkillDetails
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProductionServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val capacity = 5

	private val resource = tile(x = 2, y = 0, mapId = 2, name = "Copper vein", skin = "copper")
	private val workshop = tile(x = 10, y = 0, mapId = 3, name = "Weaponcrafting workshop", skin = "workshop")
	private val bank = tile(x = 4, y = 5, mapId = 271, name = "Bank", skin = "bank")

	/** The scripted catalog item; its recipe costs [copperCost] copper per craft. */
	private fun dagger(copperCost: Int) = Item(
		name = "Copper Dagger",
		code = "copper_dagger",
		level = 1,
		type = "weapon",
		subtype = "dagger",
		description = "A crude dagger.",
		tradeable = true,
		craft = Craft(
			skill = CraftSkill.WEAPONCRAFTING,
			level = 1,
			items = listOf(SimpleItem(code = "copper", quantity = copperCost)),
			quantity = 1,
		),
	)

	/**
	 * A [GameApi] scripting one full production pass: the three moves (work
	 * position, workshop, bank) in order, gathering calls filling one slot at
	 * a time, the recipe catalog, and the craft/deposit responses.
	 */
	private fun gameApi(copperCost: Int = 3): Pair<GameApi, MutableList<Pair<String, String?>>> {
		val dagger = dagger(copperCost)
		val requests = mutableListOf<Pair<String, String?>>()

		/** What the scripted character holds in its bag at this point of the flow. */
		var carrying: List<InventorySlot> = emptyList()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path to (request.body as? TextContent)?.text
			when {
				path == "my/Kepo/action/move" -> {
					val destination = (request.body as? TextContent)?.text.orEmpty()
					val target = listOf(resource, workshop, bank)
						.first { "\"x\":${it.x},\"y\":${it.y}" in destination }
					// A move to the bank keeps the 20-unit bag the bank flows
					// assume; the work position keeps the test's 5-unit bag so
					// gathering stops at 80%.
					val maxItems = if (target == bank) 20 else capacity
					respond(
						json.encodeToString(
							GameEnvelope.serializer(MoveActionData.serializer()),
							GameEnvelope(
								MoveActionData(
									cooldown = cooldown(),
									destination = target,
									path = emptyList(),
									character = at(
										target,
										sampleCharacter(name = "Kepo", inventory = carrying),
										maxItems = maxItems,
									),
								),
							),
						),
					)
				}

				path == "my/Kepo/action/gathering" -> {
					carrying = carrying + InventorySlot(slot = carrying.size, code = "copper", quantity = 1)
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = cooldown(),
									details = SkillDetails(xp = 1, items = listOf(Drop(code = "copper", quantity = 1))),
									character = at(
										resource,
										sampleCharacter(name = "Kepo", inventory = carrying),
									),
								),
							),
						),
					)
				}

				path == "items/copper_dagger" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Item.serializer()),
						GameEnvelope(dagger),
					),
				)

				path == "maps" -> when (request.url.parameters["content_type"]) {
					"workshop" -> respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = listOf(workshop), total = 1, page = 1, size = 100, pages = 1),
						),
					)

					"bank" -> respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = listOf(bank), total = 1, page = 1, size = 100, pages = 1),
						),
					)

					else -> error("unexpected maps query: ${request.url.parameters}")
				}

				path == "my/Kepo/action/crafting" -> {
					carrying = listOf(InventorySlot(slot = 0, code = "copper_dagger", quantity = 1))
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = cooldown(),
									details = SkillDetails(xp = 6, items = listOf(Drop(code = "copper_dagger", quantity = 1))),
									character = at(
										workshop,
										sampleCharacter(
											name = "Kepo",
											inventory = listOf(InventorySlot(slot = 0, code = "copper_dagger", quantity = 1)),
										),
									),
								),
							),
						),
					)
				}

				path == "my/Kepo/action/bank/withdraw/item" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(BankItemActionData.serializer()),
						GameEnvelope(
							BankItemActionData(
								cooldown = cooldown(),
								items = emptyList(),
								bank = listOf(SimpleItem(code = "copper", quantity = 6)),
								character = at(bank, sampleCharacter(name = "Kepo"), maxItems = 20),
							),
						),
					),
				)

				path == "my/Kepo/action/bank/deposit/item" -> {
					carrying = emptyList()
					respond(
						json.encodeToString(
							GameEnvelope.serializer(BankItemActionData.serializer()),
							GameEnvelope(
								BankItemActionData(
									cooldown = cooldown(),
									items = emptyList(),
									bank = listOf(SimpleItem(code = "copper_dagger", quantity = 1)),
									character = at(bank, sampleCharacter(name = "Kepo"), maxItems = 20),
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
	fun `a full pass walks, gathers to 80 percent, crafts and banks without calling the API itself`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = capacity)
		val production = ProductionService(
			MovementService(gameApi, emptyWorld()),
			GatheringService(gameApi),
			BankService(gameApi, PassthroughBankState(gameApi)),
			BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi))),
			CraftService(gameApi),
			RecyclingService(gameApi),
		)

		val after = production.work(
			character,
			position = resource,
			craftGoal = ProductionService.CraftSpec(itemCode = "copper_dagger", quantity = 1),
		)

		assertEquals(
			listOf(
				// walk to the work position
				"my/Kepo/action/move",
				// fill 80% of the 5-slot bag (4 slots), keeping room for the output
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				// the recipe (materials check + workshop code), then the workshop walk and the craft
				"items/copper_dagger",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/crafting",
				// store everything at the bank
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
			),
			requests.map { it.first },
			"the pass must be exactly: walk, gather to 80%, resolve recipe, workshop, craft, bank",
		)

		val moves = requests.filter { it.first == "my/Kepo/action/move" }
		assertEquals("""{"x":2,"y":0,"map_id":2}""", moves[0].second, "first walk goes to the work position")
		assertEquals("""{"x":10,"y":0,"map_id":3}""", moves[1].second, "second walk goes to the craft workshop")
		assertEquals("""{"x":4,"y":5,"map_id":271}""", moves[2].second, "last walk goes to the bank")
		assertEquals(
			"""{"code":"copper_dagger"}""",
			requests.first { it.first == "my/Kepo/action/crafting" }.second,
			"quantity 1 is the schema default, so the encoder (encodeDefaults = false) omits it",
		)
		assertTrue(
			requests.none { it.first.endsWith("deposit/gold") },
			"a gold deposit must not fire: the character holds no gold",
		)
		assertTrue(after.inventory.isEmpty(), "the returned character is the post-bank one")
	}

	@Test
	fun `a craft with missing materials fails loudly before any workshop walk or craft call`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = capacity)
		val production = ProductionService(
			MovementService(gameApi, emptyWorld()),
			GatheringService(gameApi),
			BankService(gameApi, PassthroughBankState(gameApi)),
			BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi))),
			CraftService(gameApi),
			RecyclingService(gameApi),
		)

		// The recipe costs copper×3 per craft; quantity 2 needs copper×6,
		// but gathering stops at 80% of the 5-slot bag: 4.
		val failure = assertFailsWith<IllegalStateException> {
			production.work(
				character,
				position = resource,
				craftGoal = ProductionService.CraftSpec(itemCode = "copper_dagger", quantity = 2),
			)
		}

		assertTrue("2 × copper" in failure.message!!, "the copper shortfall must be named: ${failure.message}")
		assertEquals(
			listOf(
				"my/Kepo/action/move",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"items/copper_dagger",
			),
			requests.map { it.first },
			"nothing after the recipe fetch: no workshop walk, no craft, no bank",
		)
	}

	@Test
	fun `a craft goal without a quantity auto-sizes to the bag`() = runTest {
		val (gameApi, requests) = gameApi(copperCost = 1)
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = capacity)
		val production = ProductionService(
			MovementService(gameApi, emptyWorld()),
			GatheringService(gameApi),
			BankService(gameApi, PassthroughBankState(gameApi)),
			BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi))),
			CraftService(gameApi),
			RecyclingService(gameApi),
		)

		val after = production.work(
			character,
			position = resource,
			craftGoal = ProductionService.CraftSpec(itemCode = "copper_dagger"),
		)

		assertEquals(
			"""{"code":"copper_dagger","quantity":4}""",
			requests.first { it.first == "my/Kepo/action/crafting" }.second,
			"the pass gathers 80% of the 5-slot bag (4 copper) and the recipe costs 1 per dagger — the quantity auto-sizes to 4",
		)
		assertTrue(after.inventory.isEmpty(), "the auto-sized batch banks with everything else")
	}

	@Test
	fun `crafting from the bank withdraws, crafts and banks back`() = runTest {
		val (gameApi, requests) = gameApi(copperCost = 3)
		val character = sampleCharacter(name = "Kepo")
		val production = ProductionService(
			MovementService(gameApi, emptyWorld()),
			GatheringService(gameApi),
			BankService(gameApi, PassthroughBankState(gameApi)),
			BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi))),
			CraftService(gameApi),
			RecyclingService(gameApi),
		)

		production.craftFromBank(character, "copper_dagger", quantity = 2)

		assertEquals(
			listOf(
				// the recipe first (materials + workshop code)
				"items/copper_dagger",
				// withdraw the full materials at the nearest bank
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/withdraw/item",
				// craft at the matching workshop
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/crafting",
				// bank the products and leftovers
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
			),
			requests.map { it.first },
			"bank-first crafting must be: recipe, bank, withdraw, workshop, craft, bank, deposit",
		)
		val withdraw = requests.first { it.first == "my/Kepo/action/bank/withdraw/item" }
		assertEquals("""[{"code":"copper","quantity":6}]""", withdraw.second, "the recipe costs 3 copper per craft, doubled")
	}

	@Test
	fun `a bank craft never withdraws more materials than the bag holds`() = runTest {
		val (gameApi, requests) = gameApi(copperCost = 3)
		val character = sampleCharacter(name = "Kepo")
		val production = ProductionService(
			MovementService(gameApi, emptyWorld()),
			GatheringService(gameApi),
			BankService(gameApi, PassthroughBankState(gameApi)),
			BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi))),
			CraftService(gameApi),
			RecyclingService(gameApi),
		)

		// 10 daggers would need 30 copper; the 20-unit bag fits 6 (18 copper).
		production.craftFromBank(character, "copper_dagger", quantity = 10)

		assertEquals(
			"""[{"code":"copper","quantity":18}]""",
			requests.first { it.first == "my/Kepo/action/bank/withdraw/item" }.second,
			"the withdrawal is capped to what the bag holds, not the whole recipe",
		)
		assertEquals(
			"""{"code":"copper_dagger","quantity":6}""",
			requests.first { it.first == "my/Kepo/action/crafting" }.second,
			"only the materials actually withdrawn are crafted",
		)
	}

	@Test
	fun `without a craft goal the pass goes straight from gathering to the bank`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = capacity)
		val production = ProductionService(
			MovementService(gameApi, emptyWorld()),
			GatheringService(gameApi),
			BankService(gameApi, PassthroughBankState(gameApi)),
			BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi))),
			CraftService(gameApi),
			RecyclingService(gameApi),
		)

		val after = production.work(character, position = resource)

		assertEquals(
			listOf(
				"my/Kepo/action/move",
				// no craft goal: still stops at the 80% unload threshold, never the full bag
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
			),
			requests.map { it.first },
		)
		assertTrue(after.inventory.isEmpty())
	}

	@Test
	fun `gathering reports every action and every bank trip to the caller`() = runTest {
		val (gameApi, _) = gameApi()
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = capacity)
		val production = ProductionService(
			MovementService(gameApi, emptyWorld()),
			GatheringService(gameApi),
			BankService(gameApi, PassthroughBankState(gameApi)),
			BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi))),
			CraftService(gameApi),
			RecyclingService(gameApi),
		)
		val seen = mutableListOf<Int>()

		production.gather(
			character,
			position = resource,
			itemCode = "copper",
			quantity = 6,
			onProgress = { seen += InventoryFill.carried(it, "copper") },
		)

		assertEquals(
			listOf(1, 2, 3, 4, 0, 1, 2),
			seen,
			"the carried count climbs, drops at the bank trip (its 4 units deposited), then climbs again",
		)
	}

	// --- fixtures ---

	private fun tile(x: Int, y: Int, mapId: Int, name: String, skin: String) = GameMap(
		mapId = mapId,
		name = name,
		skin = skin,
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	/** Places [character] on [tile]; every scripted character carries the test's 5-slot bag unless [maxItems] says otherwise. */
	private fun at(tile: GameMap, character: Character, maxItems: Int = capacity) =
		character.copy(x = tile.x, y = tile.y, mapId = tile.mapId, inventoryMaxItems = maxItems)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-02T00:00:00Z",
		expiration = "2026-12-02T00:00:01Z",
	)
}
