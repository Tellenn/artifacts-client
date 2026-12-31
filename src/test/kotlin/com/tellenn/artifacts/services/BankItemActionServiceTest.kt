package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.DeleteItemActionData
import com.tellenn.artifacts.api.model.action.ItemActionRequest
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.MoveRequest
import com.tellenn.artifacts.api.model.action.UseItemActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BankItemActionServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val bankTile = GameMap(
		mapId = 2, name = "Bank", skin = "bank_x", x = 5, y = 5,
		layer = MapLayer.OVERWORLD, access = MapAccess(type = MapAccessType.STANDARD),
	)

	private val healthPotion = Item(
		name = "Small Health Potion", code = "small_health_potion", level = 1,
		type = "utility", subtype = "potion", description = "Heals a little.", tradeable = true,
	)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-02T00:00:00Z",
		expiration = "2026-12-02T00:00:01Z",
	)

	private fun <T> envelope(serializer: KSerializer<T>, value: T): String =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private fun <T> page(serializer: KSerializer<T>, data: List<T>): String =
		json.encodeToString(DataPage.serializer(serializer), DataPage(data, data.size, 1, 100, 1))

	private data class Script(
		val service: BankItemActionService,
		val requests: MutableList<Pair<String, String?>>,
		val bankStock: MutableMap<String, Int>,
	)

	/**
	 * A scripted account: one bank tile, one character starting empty-handed on
	 * map 1, and a bank holding [bankStock]. The action handlers honour
	 * [useRefused]/[deleteRefused] (a 476/478 from the game), [depositFails]
	 * (the re-bank), and [withdrawShrinksStockTo] (another character emptied the
	 * bank between our read and our call).
	 */
	private fun script(
		bankStock: MutableMap<String, Int> = mutableMapOf("iron_ore" to 5),
		bagCapacity: Int = 20,
		hp: Int = 100,
		useRefused: Boolean = false,
		deleteRefused: Boolean = false,
		depositFails: Boolean = false,
		withdrawShrinksStockTo: Int? = null,
	): Script {
		val requests = mutableListOf<Pair<String, String?>>()
		val states = mutableMapOf<String, Character>()
		fun stateOf(name: String): Character = states.getOrPut(name) {
			sampleCharacter(name = name, x = 0, y = 0, mapId = 1).copy(inventoryMaxItems = bagCapacity, hp = hp)
		}

		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path.startsWith("characters/") ->
					respond(envelope(Character.serializer(), stateOf(path.removePrefix("characters/"))))

				path == "maps" -> respond(page(GameMap.serializer(), listOf(bankTile)))

				path == "my/bank/items" ->
					respond(page(SimpleItem.serializer(), bankStock.map { SimpleItem(it.key, it.value) }))

				path.endsWith("/action/move") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/move")
					val probe = json.decodeFromString(MoveRequest.serializer(), checkNotNull(body))
					val next = stateOf(name).copy(x = probe.x, y = probe.y, mapId = probe.mapId ?: stateOf(name).mapId)
					states[name] = next
					respond(envelope(MoveActionData.serializer(), MoveActionData(cooldown(), bankTile, emptyList(), next)))
				}

				path.endsWith("/action/bank/deposit/item") -> {
					if (depositFails) {
						respond("""{"error":{"code":500,"message":"deposit refused"}}""", HttpStatusCode.InternalServerError)
					} else {
						val items = json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body))
						items.forEach { bankStock.merge(it.code, it.quantity, Int::plus) }
						val name = path.removePrefix("my/").removeSuffix("/action/bank/deposit/item")
						val next = stateOf(name).copy(inventory = emptyList())
						states[name] = next
						respond(
							envelope(
								BankItemActionData.serializer(),
								BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = next),
							),
						)
					}
				}

				path.endsWith("/action/bank/deposit/gold") ->
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(
								cooldown(), items = emptyList(), bank = emptyList(),
								character = stateOf(path.removePrefix("my/").removeSuffix("/action/bank/deposit/gold")).copy(gold = 0),
							),
						),
					)

				path.endsWith("/action/bank/withdraw/item") -> {
					val items = json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body))
					withdrawShrinksStockTo?.let { remaining ->
						items.forEach { bankStock[it.code] = remaining }
					}
					if (items.any { (bankStock[it.code] ?: 0) < it.quantity }) {
						respond(
							"""{"error":{"code":478,"message":"Missing required item(s)."}}""",
							HttpStatusCode(478, "Missing required item(s)."),
						)
					} else {
						items.forEach { bankStock.merge(it.code, -it.quantity, Int::plus) }
						val name = path.removePrefix("my/").removeSuffix("/action/bank/withdraw/item")
						val next = stateOf(name).copy(
							inventory = items.mapIndexed { index, item ->
								InventorySlot(slot = index, code = item.code, quantity = item.quantity)
							},
						)
						states[name] = next
						respond(
							envelope(
								BankItemActionData.serializer(),
								BankItemActionData(cooldown(), items = items, bank = emptyList(), character = next),
							),
						)
					}
				}

				path.endsWith("/action/delete") -> {
					if (deleteRefused) {
						respond(
							"""{"error":{"code":478,"message":"Missing required item(s)."}}""",
							HttpStatusCode(478, "Missing required item(s)."),
						)
					} else {
						val name = path.removePrefix("my/").removeSuffix("/action/delete")
						val probe = json.decodeFromString(ItemActionRequest.serializer(), checkNotNull(body))
						val next = stateOf(name).copy(inventory = emptyList())
						states[name] = next
						respond(
							envelope(
								DeleteItemActionData.serializer(),
								DeleteItemActionData(cooldown(), SimpleItem(probe.code, probe.quantity), next),
							),
						)
					}
				}

				path.endsWith("/action/use") -> {
					if (useRefused) {
						respond(
							"""{"error":{"code":476,"message":"This item is not a consumable."}}""",
							HttpStatusCode(476, "This item is not a consumable."),
						)
					} else {
						val name = path.removePrefix("my/").removeSuffix("/action/use")
						val probe = json.decodeFromString(ItemActionRequest.serializer(), checkNotNull(body))
						val next = stateOf(name).copy(inventory = emptyList(), hp = stateOf(name).hp + 25)
						states[name] = next
						respond(
							envelope(
								UseItemActionData.serializer(),
								UseItemActionData(cooldown(), healthPotion.copy(code = probe.code), next),
							),
						)
					}
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val movement = MovementService(gameApi, emptyWorld())
		val bank = BankService(gameApi, PassthroughBankState(gameApi))
		return Script(BankItemActionService(gameApi, bank, movement, BankErrand(movement, bank)), requests, bankStock)
	}

	@Test
	fun `destroying units withdraws exactly them and deletes them`() = runTest {
		val (service, requests, bankStock) = script(bankStock = mutableMapOf("iron_ore" to 5))

		val errand = service.destroy(sampleCharacter(name = "Aerith"), "iron_ore", 2)

		assertEquals(BankItemActionService.Action.DESTROY, errand.action)
		assertEquals("destroyed 2 ×\"iron_ore\"", errand.summary)
		assertEquals(3, bankStock["iron_ore"])
		val paths = requests.map { it.first }
		assertTrue(
			paths.indexOf("my/Aerith/action/bank/withdraw/item") < paths.indexOf("my/Aerith/action/delete"),
			"the units must be carried before the delete",
		)
		assertEquals(
			"""{"code":"iron_ore","quantity":2}""",
			requests.single { it.first.endsWith("/action/delete") }.second,
			"the delete carries the upstream SimpleItemSchema",
		)
	}

	@Test
	fun `using units withdraws them and reports the effect`() = runTest {
		val (service, _, bankStock) = script(bankStock = mutableMapOf("small_health_potion" to 3), hp = 60)

		val errand = service.use(sampleCharacter(name = "Aerith"), "small_health_potion", 1)

		assertEquals(BankItemActionService.Action.USE, errand.action)
		assertEquals("used 1 ×\"small_health_potion\" (hp 60 → 85)", errand.summary)
		assertEquals(2, bankStock["small_health_potion"])
	}

	@Test
	fun `a request larger than the bag is refused before withdrawing`() = runTest {
		val (service, requests, bankStock) = script(bankStock = mutableMapOf("iron_ore" to 5), bagCapacity = 3)

		val failure = assertFailsWith<IllegalStateException> {
			service.destroy(sampleCharacter(name = "Aerith"), "iron_ore", 5)
		}

		assertTrue(failure.message!!.contains("only 3 of 5"), failure.message)
		assertEquals(5, bankStock["iron_ore"], "nothing was withdrawn")
		assertTrue(requests.none { it.first.endsWith("/action/bank/withdraw/item") })
		assertTrue(requests.none { it.first.endsWith("/action/delete") })
	}

	@Test
	fun `a bank that shrank under the request fails without acting`() = runTest {
		val (service, requests, _) = script(
			bankStock = mutableMapOf("iron_ore" to 5),
			withdrawShrinksStockTo = 4,
		)

		val failure = assertFailsWith<IllegalStateException> {
			service.destroy(sampleCharacter(name = "Aerith"), "iron_ore", 5)
		}

		assertTrue(failure.message!!.contains("bank holds 4 of the requested 5"), failure.message)
		assertTrue(requests.none { it.first.endsWith("/action/delete") }, "no different quantity is destroyed")
	}

	@Test
	fun `a refused use re-banks the withdrawn units`() = runTest {
		val (service, _, bankStock) = script(
			bankStock = mutableMapOf("small_health_potion" to 3),
			useRefused = true,
		)

		assertFailsWith<GameApiException> {
			service.use(sampleCharacter(name = "Aerith"), "small_health_potion", 1)
		}

		assertEquals(3, bankStock["small_health_potion"], "the withdrawn unit is back in the bank")
	}

	@Test
	fun `a failed re-bank reports the units left in the bag`() = runTest {
		val (service, _, _) = script(
			bankStock = mutableMapOf("small_health_potion" to 3),
			useRefused = true,
			depositFails = true,
		)

		val failure = assertFailsWith<IllegalStateException> {
			service.use(sampleCharacter(name = "Aerith"), "small_health_potion", 1)
		}

		assertTrue(failure.message!!.contains("1 ×\"small_health_potion\" left in \"Aerith\"'s bag"), failure.message)
	}
}
