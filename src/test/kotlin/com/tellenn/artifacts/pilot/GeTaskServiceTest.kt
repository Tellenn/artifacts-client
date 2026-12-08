package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.MoveRequest
import com.tellenn.artifacts.api.model.bank.BankGoldActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.bank.DepositWithdrawGoldRequest
import com.tellenn.artifacts.api.model.bank.Gold
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.ge.GEOrderType
import com.tellenn.artifacts.api.model.ge.GeTransaction
import com.tellenn.artifacts.api.model.ge.GeTransactionActionData
import com.tellenn.artifacts.api.model.ge.GrandExchangeOrder
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.command.GeAction
import com.tellenn.artifacts.command.GeCommand
import com.tellenn.artifacts.command.GeTaskState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeTaskServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val bankTile = GameMap(
		mapId = 2, name = "Bank", skin = "bank_x", x = 5, y = 5,
		layer = MapLayer.OVERWORLD, access = MapAccess(type = MapAccessType.STANDARD),
	)

	private val geTile = GameMap(
		mapId = 3, name = "Grand Exchange", skin = "ge_x", x = 9, y = 9,
		layer = MapLayer.OVERWORLD, access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun <T> envelope(serializer: kotlinx.serialization.KSerializer<T>, value: T): String =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private lateinit var interrupts: InterruptFlag

	/**
	 * A scripted account: Aerith starts on map 1, the world hosts one bank and
	 * one GE tile, and the market has one sell order (`o1`, sunflower, 10
	 * gold/unit). Every action updates [state], so the next read sees its result.
	 * [cancelFails] makes the cancel action answer a game error instead.
	 */
	private fun script(cancelFails: Boolean = false): Triple<GeTaskService, MutableList<Pair<String, String?>>, InterruptFlag> {
		val requests = mutableListOf<Pair<String, String?>>()
		var state = sampleCharacter(name = "Aerith", x = 0, y = 0, mapId = 1)
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path == "characters/Aerith" -> respond(envelope(Character.serializer(), state))

				path == "maps" -> {
					val data = when (request.url.parameters["content_type"]) {
						"bank" -> listOf(bankTile)
						"grand_exchange" -> listOf(geTile)
						else -> error("unexpected maps filter: $path")
					}
					respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = data, total = data.size, page = 1, size = 100, pages = 1),
						),
					)
				}

				path == "grandexchange/orders/o1" -> respond(
					envelope(
						GrandExchangeOrder.serializer(),
						GrandExchangeOrder(
							id = "o1", type = GEOrderType.SELL, code = "sunflower",
							quantity = 5, price = 10, createdAt = "2026-12-07T00:00:00Z",
						),
					),
				)

				path == "my/Aerith/action/move" -> {
					val probe = json.decodeFromString(MoveRequest.serializer(), checkNotNull(body))
					val destination = listOf(bankTile, geTile).first { it.x == probe.x && it.y == probe.y }
					state = state.copy(x = destination.x, y = destination.y, mapId = destination.mapId)
					respond(
						envelope(
							MoveActionData.serializer(),
							MoveActionData(cooldown(), destination, emptyList(), state),
						),
					)
				}

				path == "my/Aerith/action/bank/withdraw/gold" -> {
					val request = json.decodeFromString(DepositWithdrawGoldRequest.serializer(), checkNotNull(body))
					state = state.copy(gold = state.gold + request.quantity)
					respond(
						envelope(
							BankGoldActionData.serializer(),
							BankGoldActionData(cooldown(), Gold(quantity = 1000), state),
						),
					)
				}

				path == "my/Aerith/action/bank/deposit/gold" -> {
					state = state.copy(gold = 0)
					respond(
						envelope(
							BankGoldActionData.serializer(),
							BankGoldActionData(cooldown(), Gold(quantity = 1000), state),
						),
					)
				}

				path == "my/Aerith/action/bank/deposit/item" -> {
					state = state.copy(inventory = emptyList())
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = state),
						),
					)
				}

				path == "my/Aerith/action/grandexchange/cancel" -> {
					if (cancelFails) {
						respond("""{"error":{"code":404,"message":"Order not found."}}""", HttpStatusCode.NotFound)
					} else {
						state = state.copy(gold = 50)
						respond(
							envelope(
								GeTransactionActionData.serializer(),
								GeTransactionActionData(
									cooldown(),
									GeTransaction(id = "o1", code = "sunflower", quantity = 3, price = 10, totalPrice = 30),
									state,
								),
							),
						)
					}
				}

				path == "my/Aerith/action/grandexchange/buy" -> {
					state = state.copy(
						gold = state.gold - 20,
						inventory = listOf(InventorySlot(slot = 1, code = "sunflower", quantity = 2)),
					)
					respond(
						envelope(
							GeTransactionActionData.serializer(),
							GeTransactionActionData(
								cooldown(),
								GeTransaction(id = "o1", code = "sunflower", quantity = 2, price = 10, totalPrice = 20),
								state,
							),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		interrupts = InterruptFlag()
		val service = GeTaskService(
			gameApi,
			MovementService(gameApi, emptyWorld()),
			BankService(gameApi),
			InterCharacterBus(),
			interrupts,
		)
		return Triple(service, requests, interrupts)
	}

	@Test
	fun `a command is validated against its action's fields`() {
		assertFailsWith<IllegalArgumentException> { GeCommand(GeAction.BUY, quantity = 2).validated() }
		assertFailsWith<IllegalArgumentException> { GeCommand(GeAction.BUY, orderId = "o1").validated() }
		assertFailsWith<IllegalArgumentException> { GeCommand(GeAction.CREATE_SELL, code = "x", quantity = 1).validated() }
		assertFailsWith<IllegalArgumentException> {
			GeCommand(GeAction.CREATE_BUY, code = "x", quantity = 0, price = 1).validated()
		}
		GeCommand(GeAction.CANCEL, orderId = "o1").validated()
		GeCommand(GeAction.FILL, orderId = "o1", quantity = 3).validated()
		GeCommand(GeAction.CREATE_SELL, code = "x", quantity = 1, price = 7).validated()
	}

	@Test
	fun `submit queues for the alchemist, reports it and flags her interrupt`() {
		val (geTasks, requests, _) = script()

		val report = geTasks.submit(GeCommand(GeAction.CANCEL, orderId = "o1"))

		assertEquals(1L, report.id)
		assertEquals(GeTaskState.QUEUED, report.state)
		assertEquals(listOf(GeTaskState.QUEUED), geTasks.reports().map { it.state })
		assertEquals(GeTaskService.INTERRUPT_REASON, interrupts.reasonOf("Aerith"))
		assertNull(interrupts.reasonOf("Kepo"), "only the alchemist is flagged")
		assertTrue(requests.isEmpty(), "queuing touches no API")
	}

	@Test
	fun `only the alchemist takes the queued task`() = runTest {
		val (geTasks, _, _) = script()
		geTasks.submit(GeCommand(GeAction.CANCEL, orderId = "o1"))

		assertFalse(geTasks.step("Kepo"))
		assertEquals(
			GeTaskState.QUEUED,
			geTasks.reports().single().state,
			"another character must not drain the alchemist's task",
		)

		assertTrue(geTasks.step("Aerith"))
		assertEquals(GeTaskState.DONE, geTasks.reports().single().state)
	}

	@Test
	fun `a cancel task banks first, runs at the exchange and banks the proceeds`() = runTest {
		val (geTasks, requests, _) = script()
		geTasks.submit(GeCommand(GeAction.CANCEL, orderId = "o1"))

		assertTrue(geTasks.step("Aerith"))

		assertEquals(
			listOf(
				"characters/Aerith",
				"maps", // nearest bank
				"my/Aerith/action/move",
				"maps", // nearest exchange
				"my/Aerith/action/move",
				"my/Aerith/action/grandexchange/cancel",
				"maps", // back to the bank
				"my/Aerith/action/move",
				"my/Aerith/action/bank/deposit/gold",
			),
			requests.map { it.first },
		)
		assertNull(interrupts.reasonOf("Aerith"), "the step consumes the interrupt")

		val report = geTasks.reports().single()
		assertEquals(GeTaskState.DONE, report.state)
		assertEquals("cancelled order o1", report.detail)
		assertNotNull(report.finishedAt)
	}

	@Test
	fun `a failed task is reported with the API's cause and dropped, never retried`() = runTest {
		val (geTasks, _, _) = script(cancelFails = true)
		geTasks.submit(GeCommand(GeAction.CANCEL, orderId = "o1"))

		assertTrue(geTasks.step("Aerith"), "the failing pass still runs (and ends) the task")

		val report = geTasks.reports().single()
		assertEquals(GeTaskState.FAILED, report.state)
		assertTrue(report.detail!!.contains("Order not found."), "the API's message is the cause: ${report.detail}")
		assertNotNull(report.finishedAt)

		assertFalse(geTasks.step("Aerith"), "no retry: the task is gone")
	}

	@Test
	fun `a buy task withdraws the order's gold before going to the exchange`() = runTest {
		val (geTasks, requests, _) = script()
		geTasks.submit(GeCommand(GeAction.BUY, orderId = "o1", quantity = 2))

		assertTrue(geTasks.step("Aerith"))

		val paths = requests.map { it.first }
		assertTrue(
			paths.indexOf("my/Aerith/action/bank/withdraw/gold") < paths.indexOf("my/Aerith/action/grandexchange/buy"),
			"the gold must be carried before the buy",
		)
		assertEquals(
			"""{"quantity":20}""",
			requests.single { it.first == "my/Aerith/action/bank/withdraw/gold" }.second,
			"2 units at the order's 10 gold",
		)
		assertEquals(
			"""{"id":"o1","quantity":2}""",
			requests.single { it.first == "my/Aerith/action/grandexchange/buy" }.second,
		)
		assertTrue(paths.contains("my/Aerith/action/bank/deposit/item"), "the bought items are banked")
	}

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-07T00:00:00Z",
		expiration = "2026-12-07T00:00:01Z",
	)
}
