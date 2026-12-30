package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.bank.Bank
import com.tellenn.artifacts.api.model.bank.BankExpansionActionData
import com.tellenn.artifacts.api.model.bank.BankExtension
import com.tellenn.artifacts.api.model.bank.BankGoldActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.bank.Gold
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.bank.BankState
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BankServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-02T00:00:00Z",
		expiration = "2026-12-02T00:00:01Z",
	)

	/** A [GameApi] answering the bank action chain, capturing method, path and body. */
	private fun gameApi(): Pair<GameApi, MutableList<Triple<io.ktor.http.HttpMethod, String, String?>>> {
		val requests = mutableListOf<Triple<io.ktor.http.HttpMethod, String, String?>>()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += Triple(request.method, path, (request.body as? TextContent)?.text)
			when (path) {
				"my/Kepo/action/bank/deposit/item" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(BankItemActionData.serializer()),
						GameEnvelope(
							BankItemActionData(
								cooldown = cooldown(),
								items = emptyList(),
								bank = emptyList(),
								character = sampleCharacter(name = "Kepo", inventory = emptyList(), gold = 200),
							),
						),
					),
				)

				"my/Kepo/action/bank/deposit/gold" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(BankGoldActionData.serializer()),
						GameEnvelope(
							BankGoldActionData(
								cooldown = cooldown(),
								bank = Gold(quantity = 200),
								character = sampleCharacter(name = "Kepo", inventory = emptyList(), gold = 0),
							),
						),
					),
				)

				"my/Kepo/action/bank/withdraw/gold" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(BankGoldActionData.serializer()),
						GameEnvelope(
							BankGoldActionData(
								cooldown = cooldown(),
								bank = Gold(quantity = 0),
								character = sampleCharacter(name = "Kepo", inventory = emptyList(), gold = 500),
							),
						),
					),
				)

				"my/Kepo/action/bank/buy_expansion" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(BankExpansionActionData.serializer()),
						GameEnvelope(
							BankExpansionActionData(
								cooldown = cooldown(),
								transaction = BankExtension(price = 500),
								character = sampleCharacter(name = "Kepo", inventory = emptyList(), gold = 0),
							),
						),
					),
				)

				"my/bank" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Bank.serializer()),
						GameEnvelope(Bank(slots = 40, expansions = 0, nextExpansionCost = 100, gold = 500)),
					),
				)

				"my/Kepo/action/bank/withdraw/item" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(BankItemActionData.serializer()),
						GameEnvelope(
							BankItemActionData(
								cooldown = cooldown(),
								items = listOf(SimpleItem(code = "copper_ore", quantity = 5)),
								bank = emptyList(),
								character = sampleCharacter(
									name = "Kepo",
									inventory = listOf(InventorySlot(slot = 0, code = "copper_ore", quantity = 5)),
								),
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
	fun `depositing everything deposits the inventory then the gold and returns the post-gold character`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(
			name = "Kepo",
			gold = 200,
			inventory = listOf(InventorySlot(slot = 0, code = "copper_ore", quantity = 10)),
		)

		val after = BankService(gameApi, PassthroughBankState(gameApi)).depositAll(character)

		assertEquals(
			listOf("my/Kepo/action/bank/deposit/item", "my/Kepo/action/bank/deposit/gold"),
			requests.map { it.second },
			"both deposits must fire, items first",
		)
		assertEquals("""[{"code":"copper_ore","quantity":10}]""", requests[0].third)
		assertEquals("""{"quantity":200}""", requests[1].third)
		assertEquals(0, after.gold, "the returned character must come from the gold deposit response")
		assertTrue(after.inventory.isEmpty(), "the item deposit response already emptied the inventory")
	}

	@Test
	fun `a character with nothing to deposit makes no bank calls`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(name = "Kepo")

		val after = BankService(gameApi, PassthroughBankState(gameApi)).depositAll(character)

		assertTrue(requests.isEmpty(), "no deposit should fire for an empty inventory and no gold")
		assertSame(character, after, "the snapshot as given must be returned untouched")
	}

	@Test
	fun `empty inventory slots are never sent to the bank`() = runTest {
		val (gameApi, requests) = gameApi()
		// The live API lists every slot: empty ones arrive with a blank code and zero quantity.
		val character = sampleCharacter(
			name = "Kepo",
			inventory = listOf(
				InventorySlot(slot = 0, code = "copper_ore", quantity = 10),
				InventorySlot(slot = 1, code = "", quantity = 0),
				InventorySlot(slot = 2, code = "", quantity = 0),
			),
		)

		BankService(gameApi, PassthroughBankState(gameApi)).depositAll(character)

		assertEquals(
			"""[{"code":"copper_ore","quantity":10}]""",
			requests.single().third,
			"only occupied slots may reach the deposit payload (empty ones are a 422)",
		)
	}

	@Test
	fun `withdrawing items carries the exact list and returns the post-withdraw character`() = runTest {
		val (gameApi, requests) = gameApi()
		val character: Character = sampleCharacter(name = "Kepo")

		val after = BankService(gameApi, PassthroughBankState(gameApi)).withdraw(character, listOf(SimpleItem(code = "copper_ore", quantity = 5)))

		assertEquals(listOf("my/Kepo/action/bank/withdraw/item"), requests.map { it.second })
		assertEquals("""[{"code":"copper_ore","quantity":5}]""", requests.single().third)
		assertEquals(1, after.inventory.size)
	}

	@Test
	fun `withdrawing into a full bag deposits the bag first`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(
			name = "Kepo",
			inventory = (0 until 20).map { InventorySlot(slot = it, code = "junk_$it", quantity = 1) },
		).copy(inventoryMaxItems = 20)

		BankService(gameApi, PassthroughBankState(gameApi)).withdraw(character, listOf(SimpleItem(code = "copper_ore", quantity = 5)))

		assertEquals(
			listOf("my/Kepo/action/bank/deposit/item", "my/Kepo/action/bank/withdraw/item"),
			requests.map { it.second },
			"the bag must be emptied before the withdraw: a full bag is the 497 that loops forever",
		)
	}

	@Test
	fun `a withdrawal larger than the bag fails before the API call`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = 100)

		val failure = assertFailsWith<IllegalStateException> {
			BankService(gameApi, PassthroughBankState(gameApi))
				.withdraw(character, listOf(SimpleItem(code = "ash_wood", quantity = 200)))
		}

		assertTrue(requests.isEmpty(), "no API call may fire for a withdrawal the bag can never hold")
		assertTrue("200" in failure.message!! && "100" in failure.message!!, "the failure names the request and the capacity: ${failure.message}")
	}

	@Test
	fun `withdrawing with room leaves the bag alone`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(
			name = "Kepo",
			inventory = listOf(InventorySlot(slot = 0, code = "junk", quantity = 1)),
		).copy(inventoryMaxItems = 20)

		BankService(gameApi, PassthroughBankState(gameApi)).withdraw(character, listOf(SimpleItem(code = "copper_ore", quantity = 5)))

		assertEquals(
			listOf("my/Kepo/action/bank/withdraw/item"),
			requests.map { it.second },
			"no deposit may fire when the bag has room",
		)
	}

	@Test
	fun `the bank contents are read across all pages and summed per code`() = runTest {
		val requests = mutableListOf<Int>()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val page = request.url.parameters["page"]?.toInt() ?: error("bank items without a page: $path")
			requests += page
			val items = when (page) {
				1 -> listOf(SimpleItem("copper_bar", 4), SimpleItem("copper", 30))
				2 -> listOf(SimpleItem("copper_bar", 2))
				else -> error("unexpected page: $page")
			}
			respond(
				json.encodeToString(
					DataPage.serializer(SimpleItem.serializer()),
					DataPage(data = items, total = 3, page = page, size = 100, pages = 2),
				),
			)
		}
		val gameApi = GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))

		val contents = BankService(gameApi, PassthroughBankState(gameApi)).contents()

		assertEquals(mapOf("copper_bar" to 6, "copper" to 30), contents)
		assertEquals(listOf(1, 2), requests, "both pages must be read, in order")
	}

	/** A clock a test can move. */
	private class MutableClock(var now: Instant) : Clock() {
		override fun getZone(): ZoneId = ZoneOffset.UTC

		override fun withZone(zone: ZoneId): Clock = this

		override fun instant(): Instant = now
	}

	@Test
	fun `the bank shape is cached instead of read on every pass`() = runTest {
		val (gameApi, requests) = gameApi()
		val clock = MutableClock(Instant.parse("2026-12-22T10:00:00Z"))
		val service = BankService(gameApi, RecordingBankState(), clock = clock)

		val first = service.shape()
		assertEquals(first, service.shape())
		assertEquals(1, requests.count { it.second == "my/bank" }, "a second pass must not re-read the bank shape")

		clock.now = clock.now.plus(Duration.ofMinutes(11))
		service.shape()
		assertEquals(2, requests.count { it.second == "my/bank" }, "past the TTL the shape is re-read once")
	}

	@Test
	fun `buying an expansion invalidates the cached bank shape`() = runTest {
		val (gameApi, requests) = gameApi()
		val service = BankService(gameApi, RecordingBankState())
		service.shape()

		service.buyExpansion(sampleCharacter(name = "Kepo"), 500)

		service.shape()
		assertEquals(2, requests.count { it.second == "my/bank" }, "the purchase changed the slots and the next cost")
	}

	/** A [BankState] recording what [BankService] tells it; resync can be made to fail. */
	private class RecordingBankState(private val resyncFailure: Exception? = null) : BankState {
		val deposits = mutableListOf<Pair<List<SimpleItem>, Int>>()
		val withdrawals = mutableListOf<Pair<List<SimpleItem>, Int>>()
		var resyncs = 0

		override suspend fun contents(): Map<String, Int> = emptyMap()

		override suspend fun gold(): Int = 0

		override suspend fun resync() {
			resyncs += 1
			resyncFailure?.let { throw it }
		}

		override suspend fun deposited(items: List<SimpleItem>, gold: Int) {
			deposits += items to gold
		}

		override suspend fun withdrawn(items: List<SimpleItem>, gold: Int) {
			withdrawals += items to gold
		}
	}

	/** A [GameApi] whose one bank call fails, like a drifted bank state would. */
	private fun failingBankApi(): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when (path) {
				"my/Kepo/action/bank/deposit/item" -> respond(
					"""{"error":{"code":422,"message":"invalid payload"}}""",
					HttpStatusCode.UnprocessableEntity,
				)

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	/**
	 * A [GameApi] whose item withdrawal answers the live zero-stock payload —
	 * 404 "Item not found.", as the game does once another character took the
	 * last copy of the code and the bank holds none of it.
	 */
	private fun itemNotFoundBankApi(): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when (path) {
				"my/Kepo/action/bank/withdraw/item" -> respond(
					"""{"error":{"code":404,"message":"Item not found."}}""",
					HttpStatusCode.NotFound,
				)

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	@Test
	fun `buying an expansion withdraws its price first, then buys at the bank`() = runTest {
		val (gameApi, requests) = gameApi()
		val state = RecordingBankState()

		val after = BankService(gameApi, state).buyExpansion(sampleCharacter(name = "Kepo"), 500)

		assertEquals(
			listOf("my/Kepo/action/bank/withdraw/gold", "my/Kepo/action/bank/buy_expansion"),
			requests.map { it.second },
			"the price must leave the bank before the purchase",
		)
		assertEquals("""{"quantity":500}""", requests[0].third)
		assertEquals(listOf(emptyList<SimpleItem>() to 500), state.withdrawals, "the local state follows the gold out")
		assertEquals("Kepo", after.name)
	}

	@Test
	fun `a failed bank call resyncs the local state and rethrows the original error`() = runTest {
		val state = RecordingBankState()
		val service = BankService(failingBankApi(), state)
		val character = sampleCharacter(
			name = "Kepo",
			inventory = listOf(InventorySlot(slot = 0, code = "copper_ore", quantity = 10)),
		)

		val failure = assertFailsWith<GameApiException> { service.depositAll(character) }

		assertEquals(422, failure.statusCode)
		assertEquals(1, state.resyncs, "a failed bank call is the signal the local state may have drifted")
		assertTrue(state.deposits.isEmpty(), "nothing is applied from a failed call")
	}

	@Test
	fun `a resync failure never masks the bank error`() = runTest {
		val state = RecordingBankState(resyncFailure = IllegalStateException("mongo down"))
		val service = BankService(failingBankApi(), state)
		val character = sampleCharacter(
			name = "Kepo",
			inventory = listOf(InventorySlot(slot = 0, code = "copper_ore", quantity = 10)),
		)

		val failure = assertFailsWith<GameApiException> { service.depositAll(character) }

		assertEquals(422, failure.statusCode, "the bank call's error must win over the resync's")
		assertEquals(1, state.resyncs)
	}

	@Test
	fun `a 404 item-not-found withdrawal is a bank stock shortfall, not a failed pass`() = runTest {
		val state = RecordingBankState()
		val service = BankService(itemNotFoundBankApi(), state)

		// The live shape (2026-12-30): Cloud asked for the bank's last
		// "mushstaff" after Renoir's trip took it — HTTP 404 (404): Item not found.
		val shortfall = assertFailsWith<BankStockShortfall> {
			service.withdraw(sampleCharacter(name = "Kepo"), listOf(SimpleItem("mushstaff", 1)))
		}

		assertEquals(404, (shortfall.cause as GameApiException).statusCode)
		assertEquals(listOf(SimpleItem("mushstaff", 1)), shortfall.requested)
		assertEquals(1, state.resyncs, "the failed call resyncs the local bank state before the shortfall surfaces")
		assertTrue(state.withdrawals.isEmpty(), "nothing is applied from a failed call")
	}
}
