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
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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

	/** The default scripted catalogs: weapons, jewelry (no gear), and the copper resource. */
	private val defaultCatalog = mapOf(
		"weaponcrafting" to listOf(copperSword, ironSword),
		"gearcrafting" to emptyList(),
		"jewelrycrafting" to listOf(copperRing),
	)

	private val woodenStick = item("wooden_stick", type = "weapon", level = 1)

	/** Non-craftable items the crew may wear, served by code. */
	private val defaultExtraItems = mapOf(woodenStick.code to woodenStick)

	/** A [GameApi] serving the scripted [catalog] plus [extraItems] by code (worn gear reads). */
	private fun gameApi(
		catalog: Map<String, List<Item>> = defaultCatalog,
		extraItems: Map<String, Item> = defaultExtraItems,
	): GameApi {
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

				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					val found = (catalog.values.flatten() + extraItems.values).firstOrNull { it.code == code }
						?: error("unexpected item: $code")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Item.serializer()),
							GameEnvelope(found),
						),
					)
				}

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
	fun `the fighter's gear need ranks combat effects over level`() = runTest {
		val sharpSword = item(
			code = "sharp_sword",
			type = "weapon",
			level = 1,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("copper", 1))),
			effects = listOf(SimpleEffect("attack_fire", 5, "Sharp.")),
		)
		val plainSword = item(
			code = "plain_sword",
			type = "weapon",
			level = 4,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("copper", 1))),
		)
		val api = gameApi(catalog = defaultCatalog + ("weaponcrafting" to listOf(sharpSword, plainSword)))

		val needs = planner(api).gearNeeds(renoir, listOf(sampleCharacter(name = "Cloud")))

		assertTrue(needs.any { it.code == "sharp_sword" }, "the fighter wants the stronger blade, not the higher-level one")
		assertFalse(needs.any { it.code == "plain_sword" })
	}

	@Test
	fun `non-fighters rank wisdom over level`() = runTest {
		val wiseHelmet = item(
			code = "wise_helmet",
			type = "helmet",
			level = 1,
			craft = Craft(skill = CraftSkill.GEARCRAFTING, level = 0, items = listOf(SimpleItem("copper", 1))),
			effects = listOf(SimpleEffect("wisdom", 3, "Wise.")),
		)
		val heavyHelmet = item(
			code = "heavy_helmet",
			type = "helmet",
			level = 4,
			craft = Craft(skill = CraftSkill.GEARCRAFTING, level = 0, items = listOf(SimpleItem("copper", 1))),
		)
		val api = gameApi(catalog = defaultCatalog + ("gearcrafting" to listOf(wiseHelmet, heavyHelmet)))

		val needs = planner(api).gearNeeds(renoir, listOf(sampleCharacter(name = "Kepo")))

		assertTrue(needs.any { it.code == "wise_helmet" }, "gatherers live on wisdom XP, whatever the level")
		assertFalse(needs.any { it.code == "heavy_helmet" })
	}

	@Test
	fun `equal effects keep the higher level`() = runTest {
		val wiseHelmet = item(
			code = "wise_helmet",
			type = "helmet",
			level = 1,
			craft = Craft(skill = CraftSkill.GEARCRAFTING, level = 0, items = listOf(SimpleItem("copper", 1))),
			effects = listOf(SimpleEffect("wisdom", 3, "Wise.")),
		)
		val sawHelmet = item(
			code = "saw_helmet",
			type = "helmet",
			level = 4,
			craft = Craft(skill = CraftSkill.GEARCRAFTING, level = 0, items = listOf(SimpleItem("copper", 1))),
			effects = listOf(SimpleEffect("wisdom", 3, "Wise, and saw-edged.")),
		)
		val api = gameApi(catalog = defaultCatalog + ("gearcrafting" to listOf(wiseHelmet, sawHelmet)))

		val needs = planner(api).gearNeeds(renoir, listOf(sampleCharacter(name = "Kepo")))

		assertTrue(needs.any { it.code == "saw_helmet" }, "same effects: the higher level breaks the tie")
		assertFalse(needs.any { it.code == "wise_helmet" })
	}

	@Test
	fun `worn gear that already has more of the effect is not re-crafted`() = runTest {
		val wornHelmet = item(
			code = "worn_helmet",
			type = "helmet",
			level = 1,
			effects = listOf(SimpleEffect("wisdom", 9, "Worn.")),
		)
		val wiseHelmet = item(
			code = "wise_helmet",
			type = "helmet",
			level = 4,
			craft = Craft(skill = CraftSkill.GEARCRAFTING, level = 0, items = listOf(SimpleItem("copper", 1))),
			effects = listOf(SimpleEffect("wisdom", 3, "Wise.")),
		)
		val api = gameApi(
			catalog = defaultCatalog + ("gearcrafting" to listOf(wiseHelmet)),
			extraItems = defaultExtraItems + ("worn_helmet" to wornHelmet),
		)

		val needs = planner(api).gearNeeds(renoir, listOf(sampleCharacter(name = "Kepo").copy(helmetSlot = "worn_helmet")))

		assertFalse(needs.any { it.code == "wise_helmet" }, "more wisdom already worn beats a higher level with less of it")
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

	@Test
	fun `the lowest crafting skill is ground first, whatever its xp per second`() = runTest {
		val cheapSword = item(
			code = "cheap_sword",
			type = "weapon",
			level = 5,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 5, items = listOf(SimpleItem("copper", 1))),
		)
		val costlyRing = item(
			code = "costly_ring",
			type = "ring",
			level = 1,
			craft = Craft(skill = CraftSkill.JEWELRYCRAFTING, level = 1, items = listOf(SimpleItem("copper", 10))),
		)
		val api = gameApi(
			catalog = defaultCatalog + mapOf(
				"weaponcrafting" to listOf(cheapSword),
				"jewelrycrafting" to listOf(costlyRing),
			),
		)
		val laggingJewelry = renoir.copy(weaponcraftingLevel = 5, jewelrycraftingLevel = 1)

		val choices = planner(api).grindChoices(laggingJewelry)

		assertEquals(
			"costly_ring",
			choices.first().code,
			"jewelrycrafting lags: it is leveled before the much better weaponcrafting recipe",
		)
		assertTrue(choices.any { it.code == "cheap_sword" }, "the higher skill stays in the ranking as the fallback")
	}

	// --- fixtures ---

	private fun item(
		code: String,
		type: String,
		level: Int,
		craft: Craft? = null,
		effects: List<SimpleEffect> = emptyList(),
	) = Item(
		name = code,
		code = code,
		level = level,
		type = type,
		subtype = "",
		description = "A scripted item.",
		tradeable = true,
		craft = craft,
		effects = effects,
	)
}
