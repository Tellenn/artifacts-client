package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CraftPlannerTest {

	private val json = GameApiHttp.DEFAULT_JSON

	/** Renoir: a fresh crafter with weapon and jewelry at level 1, gear at 0. */
	private val renoir = sampleCharacter(name = "Renoir")
		.copy(weaponcraftingLevel = 1, jewelrycraftingLevel = 1, gearcraftingLevel = 0)

	private val copperSword = item(
		code = "copper_sword",
		type = "weapon",
		level = 1,
		craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("copper", 3))),
	)

	private val ironSword = item(
		code = "iron_sword",
		type = "weapon",
		level = 5,
		craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 5, items = listOf(SimpleItem("copper", 6))),
	)

	private val copperRing = item(
		code = "copper_ring",
		type = "ring",
		level = 1,
		craft = Craft(skill = CraftSkill.JEWELRYCRAFTING, level = 1, items = listOf(SimpleItem("copper", 1))),
	)

	/** A [GameApi] serving the scripted catalogs: weapons, jewelry, and the copper resource. */
	private fun gameApi(): GameApi {
		val catalog = mapOf(
			"weaponcrafting" to listOf(copperSword, ironSword),
			"gearcrafting" to emptyList(),
			"jewelrycrafting" to listOf(copperRing),
		)
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when {
				path == "items" -> respond(
					json.encodeToString(
						DataPage.serializer(Item.serializer()),
						DataPage(
							data = catalog[request.url.parameters["craft_skill"]] ?: error("unexpected skill"),
							total = catalog.size,
							page = 1,
							size = 100,
							pages = 1,
						),
					),
				)

				path == "items/wooden_stick" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Item.serializer()),
						GameEnvelope(item("wooden_stick", type = "weapon", level = 1)),
					),
				)

				path == "resources" -> respond(
					json.encodeToString(
						DataPage.serializer(Resource.serializer()),
						DataPage(
							data = listOf(
								Resource(
									name = "Copper rocks",
									code = "copper_rocks",
									skill = GatheringSkill.MINING,
									level = 1,
									drops = listOf(DropRate(code = "copper", rate = 1, minQuantity = 1, maxQuantity = 1)),
								),
							),
							total = 1,
							page = 1,
							size = 100,
							pages = 1,
						),
					),
				)

				path == "monsters" -> respond(
					json.encodeToString(
						DataPage.serializer(com.tellenn.artifacts.api.model.monster.Monster.serializer()),
						DataPage(data = emptyList(), total = 0, page = 1, size = 100, pages = 1),
					),
				)

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	private fun planner(api: GameApi) = CraftPlanner(api, MaterialCostEstimator(api))

	@Test
	fun `gear needs are the best craftable item of each crew member's current tier`() = runTest {
		val crew = listOf(
			sampleCharacter(name = "Cloud"), // level 1, blank weapon: needs the copper sword
			sampleCharacter(name = "Kepo").copy(weaponSlot = "wooden_stick"), // already level 1 gear
			sampleCharacter(name = "Aerith").copy(level = 7), // tier 5-9: nothing craftable there yet
		)

		val needs = planner(gameApi()).gearNeeds(renoir, crew)

		assertEquals(
			listOf(
				// Cloud's blank weapon; both ring slots of the two level-1 members.
				GearDemand(code = "copper_sword", quantity = 1, level = 1),
				GearDemand(code = "copper_ring", quantity = 4, level = 1),
			),
			needs,
			"blank weapon slots of the 1-4 tier need the copper sword; the two members' two ring slots each need a ring; " +
				"the wooden stick (level 1) and the level-7 member's tier need nothing",
		)
	}

	@Test
	fun `grind choices rank by xp per estimated second`() = runTest {
		val choices = planner(gameApi()).grindChoices(renoir)

		// The ring: 1 copper (30s) + 5s craft → 38 XP over 35s = 1.09 XP/s.
		// The sword: 3 copper (90s) + 5s → 49 XP over 95s = 0.52 XP/s.
		// The iron sword is excluded: its recipe needs weaponcrafting 5.
		assertEquals(
			listOf(
				GrindCandidate(code = "copper_ring", xpPerCraft = 38, secondsPerCraft = 35.0),
				GrindCandidate(code = "copper_sword", xpPerCraft = 49, secondsPerCraft = 95.0),
			),
			choices,
			"the cheap recipe beats the material-heavy one per second — that is the whole point",
		)
	}

	// --- fixtures ---

	private fun item(code: String, type: String, level: Int, craft: Craft? = null) = Item(
		name = code,
		code = code,
		level = level,
		type = type,
		subtype = "",
		description = "A scripted item.",
		tradeable = true,
		craft = craft,
	)
}
