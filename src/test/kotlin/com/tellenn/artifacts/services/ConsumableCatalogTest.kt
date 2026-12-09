package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ConsumableCatalogTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun item(code: String, type: String, subtype: String, effect: SimpleEffect) = Item(
		name = code,
		code = code,
		level = 1,
		type = type,
		subtype = subtype,
		description = "A consumable.",
		effects = listOf(effect),
		tradeable = true,
	)

	/** A [GameApi] whose item catalog is [items], capturing each request's path and query. */
	private fun gameApi(items: List<Item>): Pair<GameApi, MutableList<String>> {
		val requests = mutableListOf<String>()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path + "?" + request.url.encodedQuery
			when (path) {
				"items" -> {
					val type = request.url.parameters["type"]
					val matching = items.filter { type == null || it.type == type }
					respond(
						json.encodeToString(
							DataPage.serializer(Item.serializer()),
							DataPage(data = matching, total = matching.size, page = 1, size = 100, pages = 1),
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
	fun `the catalog scan splits teleport potions, food and potions from both item types, then caches`() = runTest {
		val recall = item("recall_potion", "consumable", "potion", SimpleEffect("teleport", 271, "Teleports to map ID 271 when the item is used."))
		val chicken = item("cooked_chicken", "consumable", "food", SimpleEffect("heal", 80, "Restores 80 HP."))
		val health = item("health_potion", "utility", "potion", SimpleEffect("restore", 100, "Restores 100 HP."))
		val boost = item("fire_boost_potion", "utility", "potion", SimpleEffect("boost_dmg_fire", 12, "Boosts fire damage."))
		val (gameApi, requests) = gameApi(listOf(recall, chicken, health, boost))

		val catalog = GameConsumableCatalog(gameApi)
		val teleports = catalog.teleportPotions()
		val food = catalog.food()
		val potions = catalog.potions()
		val again = catalog.potions()

		assertEquals(setOf("recall_potion"), teleports.keys, "a restore potion is not travel stock")
		assertEquals(271, teleports.getValue("recall_potion").destinationMapId)
		assertEquals(setOf("cooked_chicken"), food.keys, "only the heal consumable is food")
		assertEquals(80, food.getValue("cooked_chicken").heal)
		assertEquals(setOf("recall_potion", "health_potion", "fire_boost_potion"), potions.keys, "both item types are scanned")
		assertEquals(PotionKind.TELEPORT, potions.getValue("recall_potion").kind)
		assertEquals(PotionKind.HEALING, potions.getValue("health_potion").kind)
		assertEquals(PotionKind.OTHER, potions.getValue("fire_boost_potion").kind)
		assertEquals(potions, again)
		assertEquals(
			listOf("items?type=consumable&page=1&size=100", "items?type=utility&page=1&size=100"),
			requests,
			"the catalog is fetched once per item type, then cached",
		)
	}
}
