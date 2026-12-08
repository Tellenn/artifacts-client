package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.bank.BankGoldActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.bank.Gold
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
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

		val after = BankService(gameApi).depositAll(character)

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

		val after = BankService(gameApi).depositAll(character)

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

		BankService(gameApi).depositAll(character)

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

		val after = BankService(gameApi).withdraw(character, listOf(SimpleItem(code = "copper_ore", quantity = 5)))

		assertEquals(listOf("my/Kepo/action/bank/withdraw/item"), requests.map { it.second })
		assertEquals("""[{"code":"copper_ore","quantity":5}]""", requests.single().third)
		assertEquals(1, after.inventory.size)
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

		val contents = BankService(gameApi).contents()

		assertEquals(mapOf("copper_bar" to 6, "copper" to 30), contents)
		assertEquals(listOf(1, 2), requests, "both pages must be read, in order")
	}
}
