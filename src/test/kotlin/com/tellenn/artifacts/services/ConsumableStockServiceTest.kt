package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.MoveActionData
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
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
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

class ConsumableStockServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val bankTile = GameMap(
		mapId = 271,
		name = "Bank",
		skin = "bank",
		x = 4,
		y = 5,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun item(code: String, effect: SimpleEffect) = Item(
		name = code,
		code = code,
		level = 1,
		type = "consumable",
		subtype = "potion",
		description = "A consumable.",
		effects = listOf(effect),
		tradeable = true,
	)

	private fun recall() = item("recall_potion", SimpleEffect("teleport", 271, "Teleports to map ID 271."))
	private fun forestBank() = item("forest_bank_potion", SimpleEffect("teleport", 955, "Teleports to map ID 955."))
	private fun apple() = item("apple", SimpleEffect("heal", 50, "Restores 50 HP."))
	private fun chicken() = item("cooked_chicken", SimpleEffect("heal", 80, "Restores 80 HP."))

	/** An in-memory catalog over [items]: teleport effects become travel stock, heal effects food. */
	private fun catalog(vararg items: Item): ConsumableCatalog = object : ConsumableCatalog {
		override suspend fun teleportPotions(): Map<String, TeleportPotion> =
			items.mapNotNull { item ->
				val destination = item.effects.firstOrNull { it.code == "teleport" }?.value ?: return@mapNotNull null
				item.code to TeleportPotion(item, destination)
			}.toMap()

		override suspend fun food(): Map<String, Food> =
			items.mapNotNull { item ->
				val heal = item.effects.firstOrNull { it.code == "heal" }?.value ?: return@mapNotNull null
				item.code to Food(item, heal)
			}.toMap()
	}

	private fun inventory(vararg stacks: Pair<String, Int>): List<InventorySlot> =
		stacks.mapIndexed { index, (code, quantity) -> InventorySlot(slot = index, code = code, quantity = quantity) }

	private fun Character.holding(): Map<String, Int> =
		inventory.filter { it.isOccupied }
			.groupBy({ it.code }, { it.quantity })
			.mapValues { (_, quantities) -> quantities.sum() }

	private fun Character.withHolding(held: Map<String, Int>): Character = copy(
		inventory = held.entries.filter { it.value > 0 }
			.mapIndexed { index, (code, quantity) -> InventorySlot(slot = index, code = code, quantity = quantity) },
	)

	/**
	 * A [ConsumableStockService] over a scripted transport: the account bank is
	 * [startBank] (kept in sync by deposit/withdraw), and a move parks the
	 * character on [bankTile]. Captures each request's path and body.
	 */
	private fun script(
		character: Character,
		startBank: Map<String, Int>,
		catalog: ConsumableCatalog,
	): Pair<ConsumableStockService, MutableList<Pair<String, String?>>> {
		val requests = mutableListOf<Pair<String, String?>>()
		var state = character
		val bank = startBank.toMutableMap()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(bank.map { SimpleItem(it.key, it.value) }, bank.size, 1, 100, 1),
					),
				)

				path == "maps" -> respond(
					json.encodeToString(
						DataPage.serializer(GameMap.serializer()),
						DataPage(listOf(bankTile), 1, 1, 100, 1),
					),
				)

				path == "my/${character.name}/action/move" -> {
					state = state.copy(x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId, layer = bankTile.layer)
					respond(envelope(MoveActionData.serializer(), MoveActionData(cooldown(), bankTile, emptyList(), state)))
				}

				path == "my/${character.name}/action/bank/deposit/item" -> {
					val items = json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body))
					items.forEach { bank.merge(it.code, it.quantity, Int::plus) }
					val held = state.holding().toMutableMap()
					items.forEach { held.merge(it.code, -it.quantity, Int::plus) }
					state = state.withHolding(held)
					respond(envelope(BankItemActionData.serializer(), BankItemActionData(cooldown(), items, bank.map { SimpleItem(it.key, it.value) }, state)))
				}

				path == "my/${character.name}/action/bank/withdraw/item" -> {
					val items = json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body))
					items.forEach { bank.merge(it.code, -it.quantity, Int::plus) }
					val held = state.holding().toMutableMap()
					items.forEach { held.merge(it.code, it.quantity, Int::plus) }
					state = state.withHolding(held)
					respond(envelope(BankItemActionData.serializer(), BankItemActionData(cooldown(), items, bank.map { SimpleItem(it.key, it.value) }, state)))
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val service = ConsumableStockService(BankService(gameApi), MovementService(gameApi, emptyWorld()), catalog)
		return service to requests
	}

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-03T00:00:00Z",
		expiration = "2026-12-03T00:00:01Z",
	)

	private inline fun <reified T> envelope(serializer: kotlinx.serialization.KSerializer<T>, value: T) =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private fun List<Pair<String, String?>>.bodyOf(path: String): List<SimpleItem> =
		json.decodeFromString(
			ListSerializer(SimpleItem.serializer()),
			checkNotNull(single { it.first == path }.second),
		)

	@Test
	fun `banking keeps the teleport potions and tops every kind back to two`() = runTest {
		val character = sampleCharacter(
			name = "Cloud", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId,
			inventory = inventory("recall_potion" to 1, "copper" to 5),
		)
		val (service, requests) = script(
			character,
			startBank = mapOf("recall_potion" to 10, "forest_bank_potion" to 3),
			catalog = catalog(recall(), forestBank()),
		)

		val after = service.bankAndRestockTeleports(character)

		assertEquals(
			listOf(SimpleItem("copper", 5)),
			requests.bodyOf("my/Cloud/action/bank/deposit/item"),
			"the carried recall potion is not deposited",
		)
		assertEquals(
			listOf(SimpleItem("recall_potion", 1), SimpleItem("forest_bank_potion", 2)),
			requests.bodyOf("my/Cloud/action/bank/withdraw/item"),
			"each kind is topped back to two",
		)
		assertEquals(mapOf("recall_potion" to 2, "forest_bank_potion" to 2), after.holding())
	}

	@Test
	fun `a surplus of a teleport kind is kept, never deposited`() = runTest {
		val character = sampleCharacter(
			name = "Cloud", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId,
			inventory = inventory("recall_potion" to 4),
		)
		val (service, requests) = script(character, startBank = mapOf("recall_potion" to 10), catalog = catalog(recall()))

		val after = service.bankAndRestockTeleports(character)

		assertEquals(4, after.holding().getValue("recall_potion"), "banking never removes potions")
		assertEquals(emptyList(), requests.filter { it.first.endsWith("deposit/item") || it.first.endsWith("withdraw/item") })
	}

	@Test
	fun `a fighter carrying no food takes the best food from the bank`() = runTest {
		val character = sampleCharacter(name = "Cloud", x = 0, y = 0, mapId = 1)
		val (service, requests) = script(
			character,
			startBank = mapOf("apple" to 5, "cooked_chicken" to 25),
			catalog = catalog(apple(), chicken()),
		)

		val after = service.provisionFood(character)

		assertEquals(
			listOf("my/bank/items", "maps", "my/Cloud/action/move", "my/Cloud/action/bank/withdraw/item"),
			requests.map { it.first },
			"the bank has food, so the character walks to it and withdraws",
		)
		assertEquals(
			listOf(SimpleItem("cooked_chicken", ConsumableStockService.FOOD_TARGET)),
			requests.bodyOf("my/Cloud/action/bank/withdraw/item"),
			"the highest-heal food is taken, capped at the target",
		)
		assertEquals(mapOf("cooked_chicken" to ConsumableStockService.FOOD_TARGET), after.holding())
	}

	@Test
	fun `no bank food means no bank trip`() = runTest {
		val character = sampleCharacter(name = "Cloud", x = 0, y = 0, mapId = 1)
		val (service, requests) = script(character, startBank = mapOf("copper" to 5), catalog = catalog(chicken()))

		val after = service.provisionFood(character)

		assertEquals(character, after)
		assertEquals(listOf("my/bank/items"), requests.map { it.first }, "one free bank read, no travel")
	}

	@Test
	fun `a fighter already carrying food takes none`() = runTest {
		val character = sampleCharacter(
			name = "Cloud", x = 0, y = 0, mapId = 1,
			inventory = inventory("apple" to 1),
		)
		val (service, requests) = script(character, startBank = mapOf("cooked_chicken" to 5), catalog = catalog(apple(), chicken()))

		val after = service.provisionFood(character)

		assertEquals(character, after)
		assertEquals(emptyList(), requests, "carried food is enough — no bank read, no travel")
	}
}
