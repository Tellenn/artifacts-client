package com.tellenn.artifacts.bank

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.bank.Bank
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.SimpleItem
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MongoBankStateTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val now: Instant = Instant.parse("2026-12-09T12:00:00Z")
	private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

	/** A repository keeping one document in memory, like Mongo would. */
	private fun repository(stored: Array<BankStateRecord?>): BankStateRepository {
		val repository = mock(BankStateRepository::class.java)
		doAnswer { Optional.ofNullable(stored[0]) }
			.`when`(repository).findById(BankStateRecord.ACCOUNT_ID)
		doAnswer {
			val record = it.getArgument<BankStateRecord>(0)
			stored[0] = record
			record
		}.`when`(repository).save(any(BankStateRecord::class.java) ?: BankStateRecord())
		return repository
	}

	/**
	 * A [GameApi] serving the account bank: two pages of items and the bank's
	 * gold. [failing] makes the first items read fail once (a 500) before the
	 * normal answers, to pin the retry after a lost sync.
	 */
	private fun bankApi(failing: Boolean = false): Pair<GameApi, MutableList<String>> {
		val requests = mutableListOf<String>()
		val failures = mutableListOf(failing)
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path
			when (path) {
				"my/bank/items" -> {
					if (failures.removeFirstOrNull() == true) {
						respond("""{"error":{"code":500,"message":"boom"}}""", HttpStatusCode.InternalServerError)
					} else {
						val page = request.url.parameters["page"]?.toInt() ?: error("bank items without a page")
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
				}

				"my/bank" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Bank.serializer()),
						GameEnvelope(Bank(slots = 40, expansions = 0, nextExpansionCost = 100, gold = 500)),
					),
				)

				else -> error("unexpected path: $path")
			}
		}
		val gameApi = GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
		return gameApi to requests
	}

	@Test
	fun `the first read syncs the whole bank from the game and persists it`() = runTest {
		val stored = arrayOfNulls<BankStateRecord>(1)
		val (gameApi, requests) = bankApi()
		val state = MongoBankState(repository(stored), gameApi, clock)

		assertEquals(mapOf("copper_bar" to 6, "copper" to 30), state.contents())

		assertEquals(listOf("my/bank/items", "my/bank/items", "my/bank"), requests)
		val record = stored[0] ?: error("the sync must persist the state")
		assertEquals(mapOf("copper_bar" to 6, "copper" to 30), record.items)
		assertEquals(500, record.gold)
		assertEquals(now, record.syncedAt)
	}

	@Test
	fun `later reads answer from Mongo without touching the game`() = runTest {
		val stored = arrayOfNulls<BankStateRecord>(1)
		val (gameApi, requests) = bankApi()
		val state = MongoBankState(repository(stored), gameApi, clock)
		state.contents() // the one sync of this process
		requests.clear()

		assertEquals(mapOf("copper_bar" to 6, "copper" to 30), state.contents())
		assertEquals(500, state.gold())

		assertTrue(requests.isEmpty(), "once synced, the state must answer alone")
	}

	@Test
	fun `a deposit applies its delta to the local state without re-reading the bank`() = runTest {
		val stored = arrayOfNulls<BankStateRecord>(1)
		val (gameApi, requests) = bankApi()
		val state = MongoBankState(repository(stored), gameApi, clock)
		state.contents()
		requests.clear()

		state.deposited(listOf(SimpleItem("copper_bar", 3)), gold = 10)

		assertEquals(mapOf("copper_bar" to 9, "copper" to 30), state.contents())
		assertEquals(510, state.gold())
		assertTrue(requests.isEmpty(), "an action delta must not need the game")
	}

	@Test
	fun `a withdrawal subtracts and drops an emptied code`() = runTest {
		val stored = arrayOfNulls<BankStateRecord>(1)
		val (gameApi, _) = bankApi()
		val state = MongoBankState(repository(stored), gameApi, clock)
		state.contents()

		state.withdrawn(listOf(SimpleItem("copper", 30), SimpleItem("copper_bar", 1)), gold = 40)

		assertEquals(mapOf("copper_bar" to 5), state.contents(), "a zero stack leaves the map")
		assertEquals(460, state.gold())
	}

	@Test
	fun `a failed sync is not remembered and the next read retries it`() = runTest {
		val stored = arrayOfNulls<BankStateRecord>(1)
		val (gameApi, requests) = bankApi(failing = true)
		val state = MongoBankState(repository(stored), gameApi, clock)

		assertFailsWith<com.tellenn.artifacts.api.GameApiException> { state.contents() }
		assertEquals(mapOf("copper_bar" to 6, "copper" to 30), state.contents())

		assertEquals(
			listOf("my/bank/items", "my/bank/items", "my/bank/items", "my/bank"),
			requests,
			"one failed read, then the retry reads both pages and the gold",
		)
	}

	@Test
	fun `a failed state write never breaks the caller and the next read resyncs`() = runTest {
		val stored = arrayOfNulls<BankStateRecord>(1)
		val (gameApi, requests) = bankApi()
		val repository = repository(stored)
		val state = MongoBankState(repository, gameApi, clock)
		state.contents()
		requests.clear()

		var failing = true
		doAnswer {
			if (failing) throw IllegalStateException("mongo down")
			val record = it.getArgument<BankStateRecord>(0)
			stored[0] = record
			record
		}.`when`(repository).save(any(BankStateRecord::class.java) ?: BankStateRecord())

		state.deposited(listOf(SimpleItem("copper_bar", 3))) // must not throw
		failing = false
		state.contents()

		assertEquals(listOf("my/bank/items", "my/bank/items", "my/bank"), requests, "the lost delta forces a resync")
	}
}
