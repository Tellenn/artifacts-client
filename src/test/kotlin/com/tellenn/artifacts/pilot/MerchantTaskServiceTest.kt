package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.MoveRequest
import com.tellenn.artifacts.api.model.bank.Bank
import com.tellenn.artifacts.api.model.bank.BankGoldActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.bank.DepositWithdrawGoldRequest
import com.tellenn.artifacts.api.model.bank.Gold
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.npc.NpcItemTransaction
import com.tellenn.artifacts.api.model.npc.NpcMerchantBuyRequest
import com.tellenn.artifacts.api.model.npc.NpcTransactionActionData
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.command.MerchantCommand
import com.tellenn.artifacts.command.MerchantTaskState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MerchantTaskServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val bankTile = GameMap(
		mapId = 2, name = "Bank", skin = "bank_x", x = 5, y = 5,
		layer = MapLayer.OVERWORLD, access = MapAccess(type = MapAccessType.STANDARD),
	)

	private val merchantTile = GameMap(
		mapId = 3, name = "Merchant", skin = "merchant_x", x = 9, y = 9,
		layer = MapLayer.OVERWORLD, access = MapAccess(type = MapAccessType.STANDARD),
	)

	private val listing = NPCItem(
		code = "merchant_dust",
		npc = "merchant",
		currency = "gold",
		buyPrice = 3,
		sellPrice = 1,
	)

	private fun <T> envelope(serializer: kotlinx.serialization.KSerializer<T>, value: T): String =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private lateinit var interrupts: InterruptFlag

	/**
	 * A scripted account: Aerith starts on map 1 with an empty bag, the world
	 * hosts one bank and one merchant tile, the merchant sells [listing] and
	 * the bank holds 100 gold. Every action updates the character state, so
	 * the next read sees its result.
	 */
	private fun script(): Triple<MerchantTaskService, MutableList<Pair<String, String?>>, InterruptFlag> {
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
						"npc" -> listOf(merchantTile)
						else -> error("unexpected maps filter: $path")
					}
					respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = data, total = data.size, page = 1, size = 100, pages = 1),
						),
					)
				}

				path == "npcs/items" -> {
					val code = request.url.parameters["code"]
					val matching = listOf(listing).filter { code == null || it.code == code }
					respond(
						json.encodeToString(
							DataPage.serializer(NPCItem.serializer()),
							DataPage(data = matching, total = matching.size, page = 1, size = 100, pages = 1),
						),
					)
				}

				path == "my/bank" -> respond(
					envelope(Bank.serializer(), Bank(slots = 100, expansions = 0, nextExpansionCost = 0, gold = 100)),
				)

				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(data = emptyList(), total = 0, page = 1, size = 100, pages = 1),
					),
				)

				path == "my/Aerith/action/move" -> {
					val probe = json.decodeFromString(MoveRequest.serializer(), checkNotNull(body))
					val destination = listOf(bankTile, merchantTile).first { it.x == probe.x && it.y == probe.y }
					state = state.copy(x = destination.x, y = destination.y, mapId = destination.mapId)
					respond(envelope(MoveActionData.serializer(), MoveActionData(cooldown(), destination, emptyList(), state)))
				}

				path == "my/Aerith/action/bank/withdraw/gold" -> {
					val quantity = json.decodeFromString(DepositWithdrawGoldRequest.serializer(), checkNotNull(body)).quantity
					state = state.copy(gold = state.gold + quantity)
					respond(envelope(BankGoldActionData.serializer(), BankGoldActionData(cooldown(), Gold(1000), state)))
				}

				path == "my/Aerith/action/bank/deposit/gold" -> {
					state = state.copy(gold = 0)
					respond(envelope(BankGoldActionData.serializer(), BankGoldActionData(cooldown(), Gold(1000), state)))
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

				path == "my/Aerith/action/npc/buy" -> {
					val buy = json.decodeFromString(NpcMerchantBuyRequest.serializer(), checkNotNull(body))
					val total = listing.buyPrice!! * buy.quantity
					state = state.copy(
						gold = state.gold - total,
						inventory = listOf(InventorySlot(slot = 1, code = buy.code, quantity = buy.quantity)),
					)
					respond(
						envelope(
							NpcTransactionActionData.serializer(),
							NpcTransactionActionData(
								cooldown(),
								NpcItemTransaction(buy.code, buy.quantity, listing.currency, listing.buyPrice, total),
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
		val movement = MovementService(gameApi, emptyWorld())
		val bank = BankService(gameApi)
		interrupts = InterruptFlag()
		val service = MerchantTaskService(
			gameApi,
			MerchantService(gameApi, movement, bank),
			movement,
			bank,
			InterCharacterBus(),
			interrupts,
		)
		return Triple(service, requests, interrupts)
	}

	@Test
	fun `submit queues for the alchemist, reports it and flags her interrupt`() {
		val (merchantTasks, requests, _) = script()

		val report = merchantTasks.submit(MerchantCommand("merchant", "merchant_dust", 3))

		assertEquals(1L, report.id)
		assertEquals(MerchantTaskState.QUEUED, report.state)
		assertEquals(listOf(MerchantTaskState.QUEUED), merchantTasks.reports().map { it.state })
		assertEquals(MerchantTaskService.INTERRUPT_REASON, interrupts.reasonOf("Aerith"))
		assertNull(interrupts.reasonOf("Kepo"), "only the alchemist is flagged")
		assertTrue(requests.isEmpty(), "queuing touches no API")
	}

	@Test
	fun `only the alchemist takes the queued purchase`() = runTest {
		val (merchantTasks, _, _) = script()
		merchantTasks.submit(MerchantCommand("merchant", "merchant_dust", 3))

		assertFalse(merchantTasks.step("Kepo"))
		assertEquals(
			MerchantTaskState.QUEUED,
			merchantTasks.reports().single().state,
			"another character must not drain the alchemist's task",
		)

		assertTrue(merchantTasks.step("Aerith"))
		assertEquals(MerchantTaskState.DONE, merchantTasks.reports().single().state)
	}

	@Test
	fun `a purchase withdraws the currency, buys at the merchant and banks the items`() = runTest {
		val (merchantTasks, requests, _) = script()
		merchantTasks.submit(MerchantCommand("merchant", "merchant_dust", 3))

		assertTrue(merchantTasks.step("Aerith"))

		val paths = requests.map { it.first }
		assertTrue(
			paths.indexOf("my/Aerith/action/bank/withdraw/gold") < paths.indexOf("my/Aerith/action/npc/buy"),
			"the gold must be carried before the buy",
		)
		assertEquals(
			"""{"quantity":9}""",
			requests.single { it.first == "my/Aerith/action/bank/withdraw/gold" }.second,
			"3 units at the listing's 3 gold",
		)
		assertEquals(
			"""{"code":"merchant_dust","quantity":3}""",
			requests.single { it.first == "my/Aerith/action/npc/buy" }.second,
		)
		assertTrue(paths.contains("my/Aerith/action/bank/deposit/item"), "the bought items are banked")

		val report = merchantTasks.reports().single()
		assertEquals(MerchantTaskState.DONE, report.state)
		assertEquals("bought 3 ×\"merchant_dust\" from \"merchant\" for 9 gold", report.detail)
		assertNotNull(report.finishedAt)
		assertNull(interrupts.reasonOf("Aerith"), "the step consumes the interrupt")
	}

	@Test
	fun `an unknown listing fails the task and is dropped, never retried`() = runTest {
		val (merchantTasks, _, _) = script()
		merchantTasks.submit(MerchantCommand("merchant", "not_sold", 1))

		assertTrue(merchantTasks.step("Aerith"), "the failing pass still runs (and ends) the task")

		val report = merchantTasks.reports().single()
		assertEquals(MerchantTaskState.FAILED, report.state)
		assertTrue(report.detail!!.contains("no listing"), "the cause names the missing listing: ${report.detail}")
		assertNotNull(report.finishedAt)

		assertFalse(merchantTasks.step("Aerith"), "no retry: the task is gone")
	}

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-08T00:00:00Z",
		expiration = "2026-12-08T00:00:01Z",
	)
}
