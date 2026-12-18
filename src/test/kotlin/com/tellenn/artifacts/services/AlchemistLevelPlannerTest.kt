package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.services.AlchemistLevelPlanner.Activity
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class AlchemistLevelPlannerTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun recipe(code: String, skill: CraftSkill, level: Int = 1, materials: List<SimpleItem> = emptyList()) = Item(
		name = code,
		code = code,
		level = level,
		type = "consumable",
		subtype = "food",
		description = "Craftable.",
		craft = Craft(skill = skill, level = level, items = materials, quantity = 1),
		tradeable = true,
	)

	private fun spot(code: String, level: Int) =
		Resource(name = code, code = code, skill = GatheringSkill.FISHING, level = level, drops = emptyList())

	/** A planner over a scripted catalog: fishing spots, cooking recipes, alchemy recipes. */
	private fun planner(
		spots: List<Resource> = emptyList(),
		cooking: List<Item> = emptyList(),
		alchemy: List<Item> = emptyList(),
	): AlchemistLevelPlanner {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val params = request.url.parameters
			when {
				path == "resources" && params["skill"] == "fishing" -> respond(
					json.encodeToString(
						DataPage.serializer(Resource.serializer()),
						DataPage(spots, spots.size, 1, 100, 1),
					),
				)

				path == "items" && params["craft_skill"] == "cooking" -> respond(
					json.encodeToString(
						DataPage.serializer(Item.serializer()),
						DataPage(cooking, cooking.size, 1, 100, 1),
					),
				)

				path == "items" && params["craft_skill"] == "alchemy" -> respond(
					json.encodeToString(
						DataPage.serializer(Item.serializer()),
						DataPage(alchemy, alchemy.size, 1, 100, 1),
					),
				)

				else -> error("unexpected path: $path $params")
			}
		}
		val gameApi = GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
		return AlchemistLevelPlanner(gameApi, CraftPlanner(gameApi, MaterialCostEstimator(gameApi)))
	}

	@Test
	fun `the lowest trade is trained first`() = runTest {
		val aerith = sampleCharacter("Aerith").copy(fishingLevel = 8, cookingLevel = 3, alchemyLevel = 5)
		val planner = planner(
			cooking = listOf(recipe("cooked_gudgeon", CraftSkill.COOKING)),
			alchemy = listOf(recipe("health_potion", CraftSkill.ALCHEMY)),
		)

		assertEquals(
			Activity.Craft(CraftSkill.COOKING, "cooked_gudgeon"),
			planner.next(aerith),
			"cooking (3) is behind fishing (8) and alchemy (5)",
		)
	}

	@Test
	fun `fishing resolves to the best spot her level unlocks`() = runTest {
		val aerith = sampleCharacter("Aerith").copy(fishingLevel = 5, cookingLevel = 9, alchemyLevel = 9)
		val planner = planner(spots = listOf(spot("gudgeon_spot", 1), spot("shrimp_spot", 10), spot("trout_spot", 20)))

		assertEquals(Activity.Fish("gudgeon_spot"), planner.next(aerith), "level 5 cannot fish the level-10 spot")
	}

	@Test
	fun `a trade with nothing available falls through to the next`() = runTest {
		val aerith = sampleCharacter("Aerith").copy(fishingLevel = 1, cookingLevel = 4, alchemyLevel = 9)
		val planner = planner(
			spots = listOf(spot("trout_spot", 20)),
			cooking = listOf(recipe("cooked_gudgeon", CraftSkill.COOKING)),
		)

		assertEquals(
			Activity.Craft(CraftSkill.COOKING, "cooked_gudgeon"),
			planner.next(aerith),
			"no fishing spot at her level, so cooking takes the pass",
		)
	}

	@Test
	fun `the xp fraction breaks a level tie`() = runTest {
		val aerith = sampleCharacter("Aerith").copy(
			fishingLevel = 3, fishingXp = 90,
			cookingLevel = 3, cookingXp = 10,
			alchemyLevel = 9,
		)
		val planner = planner(
			cooking = listOf(recipe("cooked_gudgeon", CraftSkill.COOKING)),
			alchemy = listOf(recipe("health_potion", CraftSkill.ALCHEMY)),
		)

		assertEquals(
			Activity.Craft(CraftSkill.COOKING, "cooked_gudgeon"),
			planner.next(aerith),
			"cooking is 3.1, fishing 3.9: the lower progress is trained",
		)
	}

	@Test
	fun `consumable units count what her craftable recipes could spend`() = runTest {
		val aerith = sampleCharacter("Aerith").copy(alchemyLevel = 10, cookingLevel = 10)
		val planner = planner(
			alchemy = listOf(
				recipe("health_potion", CraftSkill.ALCHEMY, level = 1, materials = listOf(SimpleItem("sunflower", 2))),
				recipe("high_potion", CraftSkill.ALCHEMY, level = 50, materials = listOf(SimpleItem("sunflower", 9))),
			),
		)

		assertEquals(
			2 * ConsumableStockService.MAX_CRAFTS_PER_PASS,
			planner.consumableUnits(aerith, "sunflower"),
			"only the craftable recipe counts, at its units per craft times the pass bound",
		)
		assertEquals(0, planner.consumableUnits(aerith, "iron_ore"), "no recipe uses it")
	}

	@Test
	fun `nothing resolvable means no activity`() = runTest {
		val aerith = sampleCharacter("Aerith")

		assertEquals(null, planner().next(aerith), "no spots and no recipes: the starter fallback runs")
	}
}
