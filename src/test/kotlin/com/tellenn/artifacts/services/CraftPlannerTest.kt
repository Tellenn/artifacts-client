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
	private val copper = item("copper", type = "resource", level = 1)

	/** Non-craftable items the crew may wear, served by code. */
	private val defaultExtraItems = mapOf(woodenStick.code to woodenStick, copper.code to copper)

	/** A [GameApi] serving the scripted [catalog] plus [extraItems] by code (worn gear reads). */
	private fun gameApi(
		catalog: Map<String, List<Item>> = defaultCatalog,
		extraItems: Map<String, Item> = defaultExtraItems,
		resources: List<Resource> = listOf(
			Resource(
				name = "Copper rocks",
				code = "copper_rocks",
				skill = GatheringSkill.MINING,
				level = 1,
				drops = listOf(DropRate(code = "copper", rate = 1, minQuantity = 1, maxQuantity = 1)),
			),
		),
	): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when {
				path == "items" -> {
					// Ingredients are queried by material (the cooking policy
					// checks who else uses them), recipes by skill.
					val material = request.url.parameters["craft_material"]
					val data = if (material != null) {
						catalog.values.flatten().filter { item ->
							item.craft?.items?.any { it.code == material } == true
						}
					} else {
						catalog[request.url.parameters["craft_skill"]] ?: error("unexpected skill")
					}
					respond(
						json.encodeToString(
							DataPage.serializer(Item.serializer()),
							DataPage(data = data, total = data.size, page = 1, size = 100, pages = 1),
						),
					)
				}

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

				path == "resources" -> {
					val drop = request.url.parameters["drop"]
					val data = resources.filter { resource -> drop == null || resource.drops.any { it.code == drop } }
					respond(
						json.encodeToString(
							DataPage.serializer(Resource.serializer()),
							DataPage(data = data, total = data.size, page = 1, size = 100, pages = 1),
						),
					)
				}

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
	fun `the level window follows the owner's rule`() {
		assertEquals(5..10, craftLevelWindow(12), "skill 12 targets item levels 5-10")
		assertEquals(10..15, craftLevelWindow(18), "skill 18 targets item levels 10-15")
		assertEquals(1..4, craftLevelWindow(4), "below 5 the whole reachable ladder is the window")
	}

	@Test
	fun `the stock targets two copies of each plain weapon in the level window`() = runTest {
		fun weapon(code: String, level: Int) = item(
			code,
			type = "weapon",
			level = level,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = level, items = listOf(SimpleItem("copper", 1))),
		)
		val belowWindow = weapon("below_window", 4)
		val low = weapon("low_sword", 5)
		val high = weapon("high_sword", 10)
		val aboveWindow = weapon("above_window", 11)
		val tooHigh = weapon("too_high", 12) // craftable at 12, but outside the 5-10 window
		val api = gameApi(
			catalog = mapOf(
				"weaponcrafting" to listOf(belowWindow, low, high, aboveWindow, tooHigh),
				"gearcrafting" to emptyList(),
				"jewelrycrafting" to emptyList(),
			),
		)

		val needs = planner(api).gearNeeds(renoir.copy(weaponcraftingLevel = 12), crew = emptyList())

		assertEquals(
			listOf(
				GearDemand(code = "high_sword", quantity = 2, level = 10),
				GearDemand(code = "low_sword", quantity = 2, level = 5),
			),
			needs,
			"only the 5-10 window is stocked, two copies per weapon, highest level first",
		)
	}

	@Test
	fun `the stock plans weapons before the other gear`() = runTest {
		val armor = item(
			"aaa_armor",
			type = "body_armor",
			level = 1,
			craft = Craft(skill = CraftSkill.GEARCRAFTING, level = 1, items = listOf(SimpleItem("copper", 1))),
		)
		val sword = item(
			"zzz_sword",
			type = "weapon",
			level = 1,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("copper", 1))),
		)
		val pickaxe = item(
			"aaa_pickaxe",
			type = "weapon",
			level = 1,
			subtype = "tool",
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("copper", 1))),
		)
		val api = gameApi(
			catalog = mapOf(
				"weaponcrafting" to listOf(sword, pickaxe),
				"gearcrafting" to listOf(armor),
				"jewelrycrafting" to emptyList(),
			),
		)

		val needs = planner(api).gearNeeds(renoir.copy(gearcraftingLevel = 1), crew = emptyList())

		assertEquals(
			listOf(
				GearDemand(code = "zzz_sword", quantity = 2, level = 1),
				GearDemand(code = "aaa_armor", quantity = 1, level = 1),
				GearDemand(code = "aaa_pickaxe", quantity = 1, level = 1),
			),
			needs,
			"the weapon leads at equal level and worse code order; the tool is no weapon for the fighter",
		)
	}

	@Test
	fun `banked and worn copies count against the stock`() = runTest {
		val sword = item(
			"copper_sword",
			type = "weapon",
			level = 1,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("copper", 1))),
		)
		val api = gameApi(
			catalog = mapOf(
				"weaponcrafting" to listOf(sword),
				"gearcrafting" to emptyList(),
				"jewelrycrafting" to emptyList(),
			),
		)
		val planner = planner(api)
		val cloud = sampleCharacter(name = "Cloud").copy(weaponSlot = "copper_sword")

		assertEquals(
			emptyList(),
			planner.gearNeeds(renoir, emptyList(), bankStock = mapOf("copper_sword" to 2)),
			"two banked copies fill the weapon stock",
		)
		assertEquals(
			listOf(GearDemand("copper_sword", quantity = 1, level = 1)),
			planner.gearNeeds(renoir, emptyList(), bankStock = mapOf("copper_sword" to 1)),
			"one banked copy leaves one more to reach two",
		)
		assertEquals(
			emptyList(),
			planner.gearNeeds(renoir, listOf(cloud), bankStock = mapOf("copper_sword" to 1)),
			"a worn copy and a banked one are the two",
		)
		assertEquals(
			listOf(GearDemand("copper_sword", quantity = 1, level = 1)),
			planner.gearNeeds(renoir, listOf(cloud)),
			"a worn copy is owned too: one more is missing",
		)
		assertEquals(
			listOf(GearDemand("copper_sword", quantity = 2, level = 1)),
			planner.gearNeeds(renoir, emptyList()),
			"nothing owned: the stock asks for both copies",
		)
	}

	@Test
	fun `task-material recipes are marked rare and planned after the plain ones`() = runTest {
		val plain = item(
			"iron_sword",
			type = "weapon",
			level = 10,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 10, items = listOf(SimpleItem("copper", 1))),
		)
		val rare = item(
			"cursed_sword",
			type = "weapon",
			level = 10,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 10, items = listOf(SimpleItem("magical_cure", 1))),
		)
		val cure = item("magical_cure", type = "resource", level = 10, subtype = "task")
		val api = gameApi(
			catalog = mapOf(
				"weaponcrafting" to listOf(plain, rare),
				"gearcrafting" to emptyList(),
				"jewelrycrafting" to emptyList(),
			),
			extraItems = defaultExtraItems + ("magical_cure" to cure),
		)
		val seasoned = renoir.copy(weaponcraftingLevel = 10)

		val needs = planner(api).gearNeeds(seasoned, emptyList())

		assertEquals(
			listOf(
				GearDemand(code = "iron_sword", quantity = 2, level = 10),
				GearDemand(code = "cursed_sword", quantity = 1, level = 10, rare = true),
			),
			needs,
			"the task-material recipe is marked rare, kept at one, and comes last",
		)
		assertEquals(
			listOf(GearDemand(code = "iron_sword", quantity = 2, level = 10)),
			planner(api).gearNeeds(seasoned, emptyList(), bankStock = mapOf("cursed_sword" to 1)),
			"the task-material item is kept at one copy",
		)
	}

	@Test
	fun `grind choices rank by xp per estimated second inside a skill`() = runTest {
		val cheapSword = item(
			"cheap_sword",
			type = "weapon",
			level = 1,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("copper", 1))),
		)
		val api = gameApi(
			catalog = defaultCatalog + mapOf("weaponcrafting" to listOf(cheapSword, copperSword)),
		)

		val choices = planner(api).grindChoices(renoir)

		// The cheap sword: 1 copper (30s) + 5s craft → 38 XP over 35s = 1.09 XP/s.
		// The heavy sword: 3 copper (90s) + 5s → 49 XP over 95s = 0.52 XP/s.
		assertEquals(
			listOf(
				GrindCandidate(code = "cheap_sword", xpPerCraft = 38, secondsPerCraft = 35.0),
				GrindCandidate(code = "copper_sword", xpPerCraft = 49, secondsPerCraft = 95.0),
			),
			choices.take(2),
			"inside a skill, the cheap recipe beats the material-heavy one per second",
		)
	}

	@Test
	fun `the crafter keeps the three skills in one bracket, weapons then armor then jewelry`() = runTest {
		// Level 10 recipes: craftable at 10+, and within ten levels of 12-15
		// so the XP penalty never zeroes them.
		fun recipe(code: String, type: String, skill: CraftSkill) = item(
			code,
			type = type,
			level = 1,
			craft = Craft(skill = skill, level = 10, items = listOf(SimpleItem("copper", 1))),
		)
		val api = gameApi(
			catalog = mapOf(
				"weaponcrafting" to listOf(recipe("a_sword", "weapon", CraftSkill.WEAPONCRAFTING)),
				"gearcrafting" to listOf(recipe("z_armor", "body_armor", CraftSkill.GEARCRAFTING)),
				"jewelrycrafting" to listOf(recipe("m_ring", "ring", CraftSkill.JEWELRYCRAFTING)),
			),
		)
		val planner = planner(api)

		assertEquals(
			"z_armor",
			planner.grindChoices(renoir.copy(weaponcraftingLevel = 15, gearcraftingLevel = 12, jewelrycraftingLevel = 12))
				.first().code,
			"w15/a12/j12: the 12 bracket is leveled before the 15, armor before jewelry",
		)
		assertEquals(
			"a_sword",
			planner.grindChoices(renoir.copy(weaponcraftingLevel = 12, gearcraftingLevel = 11, jewelrycraftingLevel = 10))
				.first().code,
			"w12/a11/j10: one bracket, so the weapon priority decides",
		)
	}

	@Test
	fun `a crafting skill a whole bracket behind is ground first, whatever its xp per second`() = runTest {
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

	@Test
	fun `a recipe the bank can pay ranks before one that must be acquired`() = runTest {
		val cheap = item(
			"a_cheap",
			type = "weapon",
			level = 1,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("copper", 1))),
		)
		val heavy = item(
			"z_heavy",
			type = "weapon",
			level = 2,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 2, items = listOf(SimpleItem("copper", 2))),
		)
		val api = gameApi(
			catalog = mapOf(
				"weaponcrafting" to listOf(cheap, heavy),
				"gearcrafting" to emptyList(),
				"jewelrycrafting" to emptyList(),
			),
		)
		val seasoned = renoir.copy(weaponcraftingLevel = 5)
		val planner = planner(api)

		assertEquals(
			"a_cheap",
			planner.grindChoices(seasoned, listOf(CraftSkill.WEAPONCRAFTING)).first().code,
			"with an empty bank the material-light recipe wins",
		)
		assertEquals(
			"z_heavy",
			planner.grindChoices(seasoned, listOf(CraftSkill.WEAPONCRAFTING), mapOf("copper" to 100)).first().code,
			"with copper banked the richer recipe wins: banked units cost a withdrawal, not a gather",
		)
	}

	@Test
	fun `grind choices never rank a task-material recipe`() = runTest {
		// The owner's doctrine (2026-12): an item that cost a rare element is
		// equipment for the crew, never leveling fodder.
		val rareSword = item(
			"rare_sword",
			type = "weapon",
			level = 1,
			craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("magical_cure", 1))),
		)
		val api = gameApi(
			catalog = mapOf(
				"weaponcrafting" to listOf(copperSword, rareSword),
				"gearcrafting" to emptyList(),
				"jewelrycrafting" to listOf(copperRing),
			),
			extraItems = defaultExtraItems +
				("magical_cure" to item("magical_cure", type = "resource", level = 1, subtype = "task")),
		)

		val choices = planner(api).grindChoices(renoir)

		assertEquals(
			listOf("copper_sword", "copper_ring").sorted(),
			choices.map { it.code }.sorted(),
			"the task-material recipe is equipment, never a grind candidate",
		)
	}

	@Test
	fun `the opportunistic cook takes the banked recipe whose ingredients nothing else uses`() = runTest {
		val chicken = item(
			"cooked_chicken",
			type = "consumable",
			level = 1,
			subtype = "food",
			craft = Craft(skill = CraftSkill.COOKING, level = 1, items = listOf(SimpleItem("raw_chicken", 1))),
		)
		val eggSoup = item(
			"egg_soup",
			type = "consumable",
			level = 1,
			subtype = "food",
			craft = Craft(skill = CraftSkill.COOKING, level = 1, items = listOf(SimpleItem("egg", 1))),
		)
		val fishStew = item(
			"fish_stew",
			type = "consumable",
			level = 1,
			subtype = "food",
			craft = Craft(skill = CraftSkill.COOKING, level = 1, items = listOf(SimpleItem("gudgeon", 1))),
		)
		val eggPotion = item(
			"egg_potion",
			type = "utility",
			level = 1,
			craft = Craft(skill = CraftSkill.ALCHEMY, level = 1, items = listOf(SimpleItem("egg", 1))),
		)
		val api = gameApi(
			catalog = mapOf(
				"cooking" to listOf(chicken, eggSoup, fishStew),
				"alchemy" to listOf(eggPotion),
			),
			// The ingredient costs resolve the items when no resource drops them.
			extraItems = defaultExtraItems + listOf("raw_chicken", "egg", "gudgeon").associateWith {
				item(it, type = "resource", level = 1)
			},
		)
		val aerith = sampleCharacter("Aerith").copy(cookingLevel = 1)

		assertEquals(
			listOf("cooked_chicken"),
			planner(api).bankCookChoices(aerith, mapOf("raw_chicken" to 3, "egg" to 5)).map { it.code },
			"the egg is left alone (an alchemy potion uses it too), the gudgeon is not banked, " +
				"so the chicken is the only cookable recipe",
		)
		assertEquals(
			emptyList(),
			planner(api).bankCookChoices(aerith, emptyMap()).map { it.code },
			"an empty bank cooks nothing",
		)
	}

	@Test
	fun `a food recipe whose xp has run out is still a cook candidate`() = runTest {
		val oldSoup = item(
			"old_soup",
			type = "consumable",
			level = 1,
			subtype = "food",
			craft = Craft(skill = CraftSkill.COOKING, level = 1, items = listOf(SimpleItem("gudgeon", 1))),
		)
		val api = gameApi(
			catalog = mapOf("cooking" to listOf(oldSoup)),
			extraItems = defaultExtraItems + ("gudgeon" to item("gudgeon", type = "resource", level = 1)),
		)
		val veteran = sampleCharacter("Aerith").copy(cookingLevel = 20)

		assertEquals(
			listOf("old_soup"),
			planner(api).bankCookChoices(veteran, mapOf("gudgeon" to 5)).map { it.code },
			"the recipe no longer teaches at 20, but the banked fish still becomes food",
		)
	}

	@Test
	fun `gather leveling keeps only recipes whose materials are reliably gatherable`() = runTest {
		fun plank(code: String, level: Int, material: String) = item(
			code,
			type = "resource",
			level = level,
			craft = Craft(skill = CraftSkill.WOODCUTTING, level = level, items = listOf(SimpleItem(material, 10))),
		)
		val ash = plank("ash_plank", 1, "ash_wood")
		val spruce = plank("spruce_plank", 10, "spruce_wood")
		val sapPlank = plank("sap_plank", 5, "sap_drop")
		val catalog = mapOf("woodcutting" to listOf(ash, spruce, sapPlank))
		val kepo = sampleCharacter(name = "Kepo").copy(woodcuttingLevel = 12)
		val ashTree = Resource(
			name = "Ash tree", code = "ash_tree", skill = GatheringSkill.WOODCUTTING, level = 1,
			drops = listOf(
				DropRate(code = "ash_wood", rate = 1, minQuantity = 1, maxQuantity = 1),
				DropRate(code = "sap_drop", rate = 10, minQuantity = 1, maxQuantity = 1),
			),
		)
		val spruceTree = Resource(
			name = "Spruce tree", code = "spruce_tree", skill = GatheringSkill.WOODCUTTING, level = 10,
			drops = listOf(DropRate(code = "spruce_wood", rate = 1, minQuantity = 1, maxQuantity = 1)),
		)

		val choices = planner(
			gameApi(
				catalog = catalog,
				resources = listOf(ashTree, spruceTree),
				// The rare-chain check reads every material's details.
				extraItems = defaultExtraItems +
					listOf("ash_wood", "spruce_wood", "sap_drop").associateWith { item(it, type = "resource", level = 1) },
			),
		).gatherLevelChoices(kepo, CraftSkill.WOODCUTTING)

		assertEquals(
			listOf("spruce_plank"),
			choices.map { it.code },
			"ash is past its teaching window and the sap drop is too rare to level on: spruce is the target",
		)
		assertEquals(
			emptyList(),
			planner(
				gameApi(
					catalog = catalog,
					resources = listOf(ashTree, spruceTree.copy(level = 20)),
					extraItems = defaultExtraItems +
						listOf("ash_wood", "spruce_wood", "sap_drop").associateWith { item(it, type = "resource", level = 1) },
				),
			).gatherLevelChoices(kepo, CraftSkill.WOODCUTTING).map { it.code },
			"a tree above the character's level is no leveling target",
		)
	}

	// --- fixtures ---

	private fun item(
		code: String,
		type: String,
		level: Int,
		craft: Craft? = null,
		effects: List<SimpleEffect> = emptyList(),
		subtype: String = "",
	) = Item(
		name = code,
		code = code,
		level = level,
		type = type,
		subtype = subtype,
		description = "A scripted item.",
		tradeable = true,
		craft = craft,
		effects = effects,
	)
}
