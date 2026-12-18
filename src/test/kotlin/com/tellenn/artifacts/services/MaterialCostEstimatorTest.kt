package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MaterialCostEstimatorTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun item(code: String, craft: Craft? = null) = Item(
		name = code,
		code = code,
		level = 1,
		type = "resource",
		subtype = "material",
		description = "A scripted item.",
		tradeable = true,
		craft = craft,
	)

	/** A [GameApi] answering the estimator's resolution chain from [items] and [resources]. */
	private fun gameApi(items: Map<String, Item>, resources: List<Resource>): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val drop = request.url.parameters["drop"]
			when {
				path == "resources" -> respond(
					json.encodeToString(
						DataPage.serializer(Resource.serializer()),
						DataPage(data = resources.filter { r -> drop == null || r.drops.any { it.code == drop } }, total = resources.size, page = 1, size = 1, pages = 1),
					),
				)

				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Item.serializer()),
							GameEnvelope(items[code] ?: error("unexpected item: $code")),
						),
					)
				}

				path == "monsters" -> respond(
					json.encodeToString(
						DataPage.serializer(Monster.serializer()),
						DataPage(data = emptyList(), total = 0, page = 1, size = 1, pages = 1),
					),
				)

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	private fun resource(code: String, level: Int, drops: List<String>) = Resource(
		name = code,
		code = code,
		skill = GatheringSkill.MINING,
		level = level,
		drops = drops.map { DropRate(code = it, rate = 1, minQuantity = 1, maxQuantity = 1) },
	)

	@Test
	fun `a resource drop costs one gather cooldown`() = runTest {
		val api = gameApi(
			items = emptyMap(),
			resources = listOf(resource("copper_rocks", level = 1, drops = listOf("copper"))),
		)

		// 29s + max(1, floor(1/2)) = 30s per unit.
		assertEquals(30.0, MaterialCostEstimator(api).secondsPerUnit("copper"))
	}

	@Test
	fun `a crafted item costs its recipe plus the sub-materials`() = runTest {
		val api = gameApi(
			items = mapOf(
				"copper_bar" to item(
					"copper_bar",
					Craft(skill = CraftSkill.MINING, level = 1, items = listOf(SimpleItem("copper", 2))),
				),
			),
			resources = listOf(resource("copper_rocks", level = 1, drops = listOf("copper"))),
		)

		// 2 copper (30s each) + one 5s craft.
		assertEquals(65.0, MaterialCostEstimator(api).secondsPerUnit("copper_bar"))
	}

	@Test
	fun `a banked unit costs a withdrawal, not its gather`() = runTest {
		val api = gameApi(
			items = emptyMap(),
			resources = listOf(resource("copper_rocks", level = 1, drops = listOf("copper"))),
		)

		assertEquals(
			1.0,
			MaterialCostEstimator(api).secondsPerUnit("copper", stock = mapOf("copper" to 500)),
			"the bank already holds it: a withdrawal beats a 30s gather",
		)
	}

	@Test
	fun `a recipe mixes banked and fresh materials`() = runTest {
		val api = gameApi(
			items = mapOf(
				"copper_bar" to item(
					"copper_bar",
					Craft(skill = CraftSkill.MINING, level = 1, items = listOf(SimpleItem("copper", 2), SimpleItem("coal", 1))),
				),
			),
			resources = listOf(
				resource("copper_rocks", level = 1, drops = listOf("copper")),
				resource("coal_rocks", level = 4, drops = listOf("coal")),
			),
		)

		// 2 copper banked (1s each) + 1 coal gathered (29 + 2s) + one 5s craft.
		assertEquals(
			38.0,
			MaterialCostEstimator(api).secondsPerUnit("copper_bar", stock = mapOf("copper" to 10)),
		)
	}

	@Test
	fun `an item with no recipe and no resource is unknown and pessimistic`() = runTest {
		val api = gameApi(
			items = mapOf("chicken_wing" to item("chicken_wing")),
			resources = emptyList(),
		)

		assertEquals(60.0, MaterialCostEstimator(api).secondsPerUnit("chicken_wing"))
	}
}
