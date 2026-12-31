package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.SkillActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.Drop
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.shared.SkillDetails
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.services.AlchemistLevelPlanner
import com.tellenn.artifacts.services.AlchemistLevelPlanner.Activity
import com.tellenn.artifacts.services.BankErrand
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.ConsumableCatalog
import com.tellenn.artifacts.services.ConsumableStockService
import com.tellenn.artifacts.services.CraftPlanner
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.CraftingBenchmark
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.Food
import com.tellenn.artifacts.services.GatheringService
import com.tellenn.artifacts.services.GrindCandidate
import com.tellenn.artifacts.services.HuntFallback
import com.tellenn.artifacts.services.InventoryFill
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MaterialCrafter
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.Potion
import com.tellenn.artifacts.services.PotionKind
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.RecyclingService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.services.TeleportPotion
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StarterJobsTest {

	private val json = GameApiHttp.DEFAULT_JSON

	/** A small bag so the scripted gather loops stay short; a test that crafts in bulk widens it. */
	private var capacity = 2

	private val resourceTile = tile(x = 2, y = 0, mapId = 2, name = "Work spot", skin = "resource")
	private val fishingTile = tile(x = 6, y = 0, mapId = 4, name = "Fishing spot", skin = "resource")
	private val workshopTile = tile(x = 10, y = 0, mapId = 3, name = "Workshop", skin = "workshop")
	private val bankTile = tile(x = 4, y = 5, mapId = 271, name = "Bank", skin = "bank")

	/**
	 * A [GameApi] scripting one full starter pass: fetch the character, find
	 * the resource tile by content code, move, gather to full, then — when a
	 * recipe is given — resolve it, move to the workshop, craft auto-sized to
	 * the bag, and finally move to the bank and deposit everything.
	 */
	private fun script(
		name: String,
		resource: String,
		product: String?,
		drop: String,
		recipe: Craft?,
		bankStock: Map<String, Int> = emptyMap(),
		catalog: Map<String, Item> = emptyMap(),
		fishing: String? = null,
		fishingDrop: String = "gudgeon",
		/** What the scripted character already carries when the flow starts. */
		initialCarrying: List<InventorySlot> = emptyList(),
	): Pair<GameApi, MutableList<Pair<String, String?>>> {
		val requests = mutableListOf<Pair<String, String?>>()
		var moves = 0
		var harvested = 0
		var position: GameMap? = null

		/** What the scripted character holds in its bag at this point of the flow. */
		var carrying: List<InventorySlot> = initialCarrying
		val moveTargets = when {
			recipe != null -> listOf(resourceTile, workshopTile, bankTile)
			fishing != null -> listOf(fishingTile, bankTile)
			else -> listOf(resourceTile, bankTile)
		}
		val productItem = product?.let { code ->
			Item(
				name = code,
				code = code,
				level = 1,
				type = "resource",
				subtype = "product",
				description = "The starter product.",
				tradeable = true,
				craft = recipe,
			)
		}
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path to (request.body as? TextContent)?.text
			when {
				path == "characters/$name" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(kepo(name, carrying)),
					),
				)

				// Equip-for-task's cheap re-check: an empty bank, so no gear trip.
				path == "my/bank/items" -> {
					val stock = bankStock.map { (code, quantity) -> SimpleItem(code = code, quantity = quantity) }
					respond(
						json.encodeToString(
							DataPage.serializer(SimpleItem.serializer()),
							DataPage(data = stock, total = stock.size, page = 1, size = 100, pages = 1),
						),
					)
				}

				// The potion restock's servability gate: the account's crew.
				path == "my/characters" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(ListSerializer(Character.serializer())),
						GameEnvelope(listOf(kepo(name, emptyList()))),
					),
				)

				path == "my/$name/action/move" -> {
					val target = moveTargets[moves]
					moves++
					position = target
					respond(
						json.encodeToString(
							GameEnvelope.serializer(MoveActionData.serializer()),
							GameEnvelope(
								MoveActionData(
									cooldown = cooldown(),
									destination = target,
									path = emptyList(),
									character = at(target, kepo(name, carrying)),
								),
							),
						),
					)
				}

				path == "my/$name/action/gathering" -> {
					harvested++
					val gathered = if (position == fishingTile) fishingDrop else drop
					carrying = (0 until harvested).map { InventorySlot(slot = it, code = gathered, quantity = 1) }
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = cooldown(),
									details = SkillDetails(xp = 1, items = listOf(Drop(code = gathered, quantity = 1))),
									character = at(position ?: resourceTile, kepo(name, carrying)),
								),
							),
						),
					)
				}

				path == "items/$product" && productItem != null -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Item.serializer()),
						GameEnvelope(productItem),
					),
				)

				// Extra catalog entries the job resolves itself (cooking recipes).
				path.startsWith("items/") && catalog.containsKey(path.removePrefix("items/")) -> {
					val item = catalog.getValue(path.removePrefix("items/"))
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Item.serializer()),
							GameEnvelope(item),
						),
					)
				}

				// The gatherer's own drop, resolved when the bank holds a stack
				// of it (the gear re-check classifies each banked item).
				path == "items/$drop" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Item.serializer()),
						GameEnvelope(
							Item(
								name = drop,
								code = drop,
								level = 1,
								type = "resource",
								subtype = "material",
								description = "The starter drop.",
								tradeable = true,
							),
						),
					),
				)

				path == "my/$name/action/crafting" -> {
					carrying = listOf(InventorySlot(slot = 0, code = product!!, quantity = harvested))
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = cooldown(),
									details = SkillDetails(xp = 1, items = listOf(Drop(code = product, quantity = 1))),
									character = at(workshopTile, kepo(name, carrying)),
								),
							),
						),
					)
				}

				path == "maps" -> when {
					request.url.parameters["content_code"] == resource -> respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = listOf(resourceTile), total = 1, page = 1, size = 100, pages = 1),
						),
					)

					fishing != null && request.url.parameters["content_code"] == fishing -> respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = listOf(fishingTile), total = 1, page = 1, size = 100, pages = 1),
						),
					)

					request.url.parameters["content_type"] == "workshop" -> respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = listOf(workshopTile), total = 1, page = 1, size = 100, pages = 1),
						),
					)

					request.url.parameters["content_type"] == "bank" -> respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = listOf(bankTile), total = 1, page = 1, size = 100, pages = 1),
						),
					)

					else -> error("unexpected maps query: ${request.url.parameters}")
				}

				path == "my/$name/action/bank/deposit/item" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(BankItemActionData.serializer()),
						GameEnvelope(
							BankItemActionData(
								cooldown = cooldown(),
								items = emptyList(),
								bank = carrying.map { SimpleItem(code = it.code, quantity = it.quantity) },
								character = at(bankTile, kepo(name, emptyList())),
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

	/** A wired production stack over the scripted [gameApi]. */
	private fun production(gameApi: GameApi) = ProductionService(
		MovementService(gameApi, emptyWorld()),
		GatheringService(gameApi),
		BankService(gameApi, PassthroughBankState(gameApi)),
		BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi))),
		CraftService(gameApi),
		RecyclingService(gameApi),
	)

	/** A wired gatherer stack over the scripted [gameApi], including the equip-for-task re-check. */
	private fun resourceProduction(gameApi: GameApi, hunt: HuntFallback = HuntFallback { it }): ResourceProduction {
		val movement = MovementService(gameApi, emptyWorld())
		val production = production(gameApi)
		val craft = CraftService(gameApi)
		val costs = MaterialCostEstimator(gameApi)
		val bank = BankService(gameApi, PassthroughBankState(gameApi))
		val deferred = DeferredResources()
		return ResourceProduction(
			gameApi,
			movement,
			production,
			craft,
			TaskGearService(gameApi, movement, bank, EquipmentService(gameApi)),
			costs,
			bank,
			CraftingBenchmark { 1 },
			hunt,
			CraftPlanner(gameApi, costs),
			PoolServe(movement, production, craft, costs, bank, BankErrand(movement, bank), WorkPool(), deferred),
			deferred,
		)
	}

	@Test
	fun `the miner starter works the nearest copper rocks into auto-sized copper bars`() = runTest {
		val (gameApi, requests) = script(
			name = "Tellenn",
			resource = "copper_rocks",
			product = "copper_bar",
			drop = "copper",
			recipe = Craft(
				skill = CraftSkill.MINING,
				level = 1,
				items = listOf(SimpleItem(code = "copper", quantity = 1)),
				quantity = 1,
			),
		)
		val job = MinerJob(resourceProduction(gameApi))

		assertEquals(CharacterRole.MINER, job.role)
		assertEquals("copper_rocks", MinerJob.SPEC.resource)
		assertEquals("copper_bar", MinerJob.SPEC.product)

		job.pass("Tellenn")

		assertEquals(
			listOf(
				"characters/Tellenn",
				// the equip-for-task re-check: an empty bank dresses nobody
				"my/bank/items",
				// the bank-first refinement check: nothing banked, so gather as usual
				"my/bank/items",
				// the level check: the bar recipe still teaches at level 1
				"items/copper_bar",
				"maps",
				"my/Tellenn/action/move",
				// 80% of the 2-slot bag is 1 slot, rounded down: one gather, one free slot
				"my/Tellenn/action/gathering",
				"items/copper_bar",
				"maps",
				"my/Tellenn/action/move",
				"my/Tellenn/action/crafting",
				"maps",
				"my/Tellenn/action/move",
				"my/Tellenn/action/bank/deposit/item",
			),
			requests.map { it.first },
			"fetch, dress (no-op on an empty bank), check the product still teaches, find the rocks by content code, walk, fill the bag, " +
				"resolve the bar recipe, walk to the mining workshop, smelt, bank",
		)
		assertEquals(
			"""{"code":"copper_bar"}""",
			requests.first { it.first.endsWith("/action/crafting") }.second,
			"the pass gathers 80% of the 2-slot bag (1 copper) and the recipe costs 1 per bar — " +
				"the quantity auto-sizes to 1, the schema default the encoder omits",
		)
	}

	private fun potion(code: String, kind: PotionKind, recipe: Craft) = Potion(
		Item(
			name = code,
			code = code,
			level = 1,
			type = "utility",
			subtype = "potion",
			description = "A potion.",
			craft = recipe,
			tradeable = true,
		),
		kind,
	)

	/** A cookable food: one craft turns [perCraft] × [ingredient] into one unit. */
	private fun food(code: String, ingredient: String, perCraft: Int = 1) = Item(
		name = code,
		code = code,
		level = 1,
		type = "consumable",
		subtype = "food",
		description = "Food.",
		tradeable = true,
		craft = Craft(
			skill = CraftSkill.COOKING,
			level = 1,
			items = listOf(SimpleItem(code = ingredient, quantity = perCraft)),
			quantity = 1,
		),
	)

	/** A catalog over [potions] only (no teleport stock, no food). */
	private fun potionCatalog(vararg potions: Potion): ConsumableCatalog = object : ConsumableCatalog {
		override suspend fun teleportPotions(): Map<String, TeleportPotion> = emptyMap()

		override suspend fun food(): Map<String, Food> = emptyMap()

		override suspend fun potions(): Map<String, Potion> = potions.associateBy { it.item.code }
	}

	@Test
	fun `the alchemist brews a bankable potion and never gathers in that pass`() = runTest {
		val (gameApi, requests) = script(
			name = "Aerith",
			resource = "sunflower_field",
			product = null,
			drop = "sunflower",
			recipe = null,
			bankStock = mapOf("sunflower" to 7000),
		)
		val healing = potion(
			"health_potion",
			PotionKind.HEALING,
			Craft(skill = CraftSkill.ALCHEMY, level = 1, items = listOf(SimpleItem("sunflower", 1)), quantity = 1),
		)
		val stock = ConsumableStockService(
			BankService(gameApi, PassthroughBankState(gameApi)),
			MovementService(gameApi, emptyWorld()),
			potionCatalog(healing),
			MaterialCostEstimator(gameApi),
			emptyWorld(),
			CraftService(gameApi),
		)
		val brews = mutableListOf<String>()
		val labels = mutableListOf<String>()
		val job = AlchemistCookJob(
			gameApi,
			resourceProduction(gameApi),
			stock,
			MaterialCrafter { character, code, _ ->
				brews += code
				character
			},
			CraftService(gameApi),
			mock(AlchemistLevelPlanner::class.java),
			mock(TaskGearService::class.java),
			BankService(gameApi, PassthroughBankState(gameApi)),
			HuntFallback { it },
		)

		job.pass("Aerith", PassObjective { labels += it })

		assertEquals(listOf("health_potion"), brews)
		assertEquals(
			emptyList(),
			requests.filter { it.first.endsWith("/action/gathering") },
			"the bank pays the recipe: no harvest in a brewing pass",
		)
		assertEquals(listOf("Je ravitaille l'équipe", "Je brasse des potions"), labels)
	}

	@Test
	fun `the alchemist-cook starter gathers sunflowers and banks them, no crafting`() = runTest {
		val (gameApi, requests) = script(
			name = "Aerith",
			resource = "sunflower_field",
			product = null,
			drop = "sunflower",
			recipe = null,
		)
		val stock = ConsumableStockService(
			BankService(gameApi, PassthroughBankState(gameApi)),
			MovementService(gameApi, emptyWorld()),
			ConsumableCatalog.Empty,
			MaterialCostEstimator(gameApi),
			emptyWorld(),
			CraftService(gameApi),
		)
		val aerith = sampleCharacter(name = "Aerith").copy(inventoryMaxItems = capacity)
		val planner = mock(AlchemistLevelPlanner::class.java)
		doReturn(20).`when`(planner).consumableUnits(aerith, "sunflower")
		val job = AlchemistCookJob(
			gameApi,
			resourceProduction(gameApi),
			stock,
			MaterialCrafter { character, _, _ -> character },
			CraftService(gameApi),
			// No catalogs loaded: the level planner has nothing to say, the starter runs.
			planner,
			mock(TaskGearService::class.java),
			BankService(gameApi, PassthroughBankState(gameApi)),
			HuntFallback { it },
		)

		assertEquals(CharacterRole.ALCHEMIST_COOK, job.role)
		assertEquals("sunflower_field", AlchemistCookJob.SPEC.resource)
		assertEquals(null, AlchemistCookJob.SPEC.product)

		job.pass("Aerith")

		assertEquals(
			listOf(
				"characters/Aerith",
				"my/bank/items",
				"my/characters",
				"characters/Aerith",
				"my/bank/items",
				"maps",
				"my/Aerith/action/move",
				"my/Aerith/action/gathering",
				"maps",
				"my/Aerith/action/move",
				"my/Aerith/action/bank/deposit/item",
			),
			requests.map { it.first },
			"no recipe lookup, no workshop walk, no crafting — straight from the field to the bank, " +
				"after one gather (80% of the 2-slot bag rounds down to 1)",
		)
	}

	@Test
	fun `the alchemist does not gather what the bank covers - one task pass when she cannot fish`() = runTest {
		val (gameApi, requests) = script(
			name = "Aerith",
			resource = "sunflower_field",
			product = null,
			drop = "sunflower",
			recipe = null,
			bankStock = mapOf("sunflower" to 7000),
			catalog = mapOf("cooked_gudgeon" to food("cooked_gudgeon", "gudgeon")),
		)
		val stock = ConsumableStockService(
			BankService(gameApi, PassthroughBankState(gameApi)),
			MovementService(gameApi, emptyWorld()),
			ConsumableCatalog.Empty,
			MaterialCostEstimator(gameApi),
			emptyWorld(),
			CraftService(gameApi),
		)
		val aerith = sampleCharacter(name = "Aerith").copy(inventoryMaxItems = capacity)
		val planner = mock(AlchemistLevelPlanner::class.java)
		doReturn(Activity.Craft(CraftSkill.COOKING, "cooked_gudgeon")).`when`(planner).next(aerith, mapOf("sunflower" to 7000))
		doReturn(0).`when`(planner).consumableUnits(aerith, "sunflower")
		val taskGear = mock(TaskGearService::class.java)
		doReturn(aerith).`when`(taskGear).equipWisdomGear(aerith)
		val tasks = mutableListOf<String>()
		val labels = mutableListOf<String>()
		val job = AlchemistCookJob(
			gameApi,
			resourceProduction(gameApi),
			stock,
			// The bank holds no cooking ingredient: the ladder gives up.
			MaterialCrafter { _, _, _ -> null },
			CraftService(gameApi),
			planner,
			taskGear,
			BankService(gameApi, PassthroughBankState(gameApi)),
			HuntFallback { tasks += it.name; it },
		)

		job.pass("Aerith", PassObjective { labels += it })

		assertEquals(
			emptyList(),
			requests.filter { it.first.endsWith("/action/gathering") },
			"7000 banked sunflowers cover her recipes: no harvest",
		)
		assertEquals(listOf("Aerith"), tasks, "a blocked pass runs one task instead")
		assertEquals("Stock de sunflower suffisant - je fais une tâche", labels.last())
	}

	@Test
	fun `the alchemist fishes instead of running a task when nothing else needs her`() = runTest {
		val (gameApi, requests) = script(
			name = "Aerith",
			resource = "sunflower_field",
			product = null,
			drop = "sunflower",
			recipe = null,
			bankStock = mapOf("sunflower" to 7000),
			catalog = mapOf("cooked_gudgeon" to food("cooked_gudgeon", "gudgeon")),
			fishing = "gudgeon_spot",
		)
		val stock = ConsumableStockService(
			BankService(gameApi, PassthroughBankState(gameApi)),
			MovementService(gameApi, emptyWorld()),
			ConsumableCatalog.Empty,
			MaterialCostEstimator(gameApi),
			emptyWorld(),
			CraftService(gameApi),
		)
		val aerith = sampleCharacter(name = "Aerith").copy(inventoryMaxItems = capacity)
		val planner = mock(AlchemistLevelPlanner::class.java)
		doReturn(Activity.Craft(CraftSkill.COOKING, "cooked_gudgeon")).`when`(planner).next(aerith, mapOf("sunflower" to 7000))
		doReturn(0).`when`(planner).consumableUnits(aerith, "sunflower")
		doReturn("gudgeon_spot").`when`(planner).bestFishingSpot(aerith)
		val taskGear = mock(TaskGearService::class.java)
		doReturn(aerith).`when`(taskGear).equipWisdomGear(aerith)
		val tasks = mutableListOf<String>()
		val labels = mutableListOf<String>()
		val job = AlchemistCookJob(
			gameApi,
			resourceProduction(gameApi),
			stock,
			// The bank holds no cooking ingredient: the ladder gives up.
			MaterialCrafter { _, _, _ -> null },
			CraftService(gameApi),
			planner,
			taskGear,
			BankService(gameApi, PassthroughBankState(gameApi)),
			HuntFallback { tasks += it.name; it },
		)

		job.pass("Aerith", PassObjective { labels += it })

		assertEquals(emptyList(), tasks, "a fishable pass never falls back to a task")
		assertEquals(
			1,
			requests.count { it.first.endsWith("/action/gathering") },
			"the fishing pass gathers at her best spot (one gather fills the 2-slot bag)",
		)
		assertTrue(
			labels.contains("Stock de sunflower suffisant - je pêche à gudgeon_spot"),
			"the fallback announces the fishing pass, not a task",
		)
	}

	@Test
	fun `the alchemist-cook gathers when the bank cannot cover the leveling craft`() = runTest {
		val (gameApi, requests) = script(
			name = "Aerith",
			resource = "sunflower_field",
			product = null,
			drop = "sunflower",
			recipe = null,
			catalog = mapOf("cooked_gudgeon" to food("cooked_gudgeon", "gudgeon")),
		)
		val stock = ConsumableStockService(
			BankService(gameApi, PassthroughBankState(gameApi)),
			MovementService(gameApi, emptyWorld()),
			ConsumableCatalog.Empty,
			MaterialCostEstimator(gameApi),
			emptyWorld(),
			CraftService(gameApi),
		)
		val aerith = sampleCharacter(name = "Aerith").copy(inventoryMaxItems = capacity)
		val planner = mock(AlchemistLevelPlanner::class.java)
		doReturn(Activity.Craft(CraftSkill.COOKING, "cooked_gudgeon")).`when`(planner).next(aerith, emptyMap())
		doReturn(20).`when`(planner).consumableUnits(aerith, "sunflower")
		val taskGear = mock(TaskGearService::class.java)
		doReturn(aerith).`when`(taskGear).equipWisdomGear(aerith)
		val job = AlchemistCookJob(
			gameApi,
			resourceProduction(gameApi),
			stock,
			// The bank holds no cooking ingredient: the ladder gives up.
			MaterialCrafter { _, _, _ -> null },
			CraftService(gameApi),
			planner,
			taskGear,
			BankService(gameApi, PassthroughBankState(gameApi)),
			HuntFallback { it },
		)

		job.pass("Aerith")

		assertEquals(
			listOf(
				"characters/Aerith",
				"my/bank/items",
				"my/characters",
				"items/cooked_gudgeon",
				"characters/Aerith",
				"my/bank/items",
				"maps",
				"my/Aerith/action/move",
				"my/Aerith/action/gathering",
				"maps",
				"my/Aerith/action/move",
				"my/Aerith/action/bank/deposit/item",
			),
			requests.map { it.first },
			"the bank cannot pay a craft: the starter gathering runs as before",
		)
	}

	@Test
	fun `a bag with no room for one batch skips the leveling cook and banks instead`() = runTest {
		// The strict batch maths (owner doctrine, 2026-12-31): the bank CAN
		// pay (5 gudgeon) but the 2-unit bag already sits on its unload
		// threshold (1 of 2 carried), so no batch fits — the cook is skipped
		// without ever consulting the ladder, and the pass falls through to
		// the starter flow, which banks the carried load.
		val (gameApi, requests) = script(
			name = "Aerith",
			resource = "sunflower_field",
			product = null,
			drop = "sunflower",
			recipe = null,
			bankStock = mapOf("gudgeon" to 5),
			catalog = mapOf(
				"cooked_gudgeon" to food("cooked_gudgeon", "gudgeon"),
				"gudgeon" to Item(
					name = "Gudgeon",
					code = "gudgeon",
					level = 1,
					type = "resource",
					subtype = "material",
					description = "A banked fish.",
					tradeable = true,
				),
			),
			initialCarrying = listOf(InventorySlot(slot = 0, code = "sunflower", quantity = 1)),
		)
		val aerith = sampleCharacter(
			name = "Aerith",
			inventory = listOf(InventorySlot(slot = 0, code = "sunflower", quantity = 1)),
		).copy(inventoryMaxItems = capacity)
		val planner = mock(AlchemistLevelPlanner::class.java)
		doReturn(Activity.Craft(CraftSkill.COOKING, "cooked_gudgeon")).`when`(planner).next(aerith, mapOf("gudgeon" to 5))
		doReturn(20).`when`(planner).consumableUnits(aerith, "sunflower")
		val taskGear = mock(TaskGearService::class.java)
		doReturn(aerith).`when`(taskGear).equipWisdomGear(aerith)
		val stock = ConsumableStockService(
			BankService(gameApi, PassthroughBankState(gameApi)),
			MovementService(gameApi, emptyWorld()),
			ConsumableCatalog.Empty,
			MaterialCostEstimator(gameApi),
			emptyWorld(),
			CraftService(gameApi),
		)
		val job = AlchemistCookJob(
			gameApi,
			resourceProduction(gameApi),
			stock,
			// The bag leaves no room: the ladder must never even be asked —
			// the old sizing forced one batch and made it fail loudly.
			MaterialCrafter { _, _, _ -> error("the leveling cook must be skipped, not brewed") },
			CraftService(gameApi),
			planner,
			taskGear,
			BankService(gameApi, PassthroughBankState(gameApi)),
			HuntFallback { it },
		)

		job.pass("Aerith")

		val paths = requests.map { it.first }
		assertTrue(paths.contains("items/cooked_gudgeon"), "the leveling cook was picked and its recipe resolved")
		assertFalse(paths.contains("my/Aerith/action/crafting"), "no craft action fires: the bag leaves no room for a batch")
		assertTrue(paths.contains("my/Aerith/action/bank/deposit/item"), "the pass falls back to the starter flow and banks the carried load")
	}

	@Test
	fun `the alchemist-cook cooks banked ingredients only cooking uses before anything else`() = runTest {
		capacity = 100
		val (gameApi, requests) = script(
			name = "Aerith",
			resource = "sunflower_field",
			product = null,
			drop = "sunflower",
			recipe = null,
			bankStock = mapOf("raw_chicken" to 3),
			catalog = mapOf("cooked_chicken" to food("cooked_chicken", "raw_chicken")),
		)
		val stock = ConsumableStockService(
			BankService(gameApi, PassthroughBankState(gameApi)),
			MovementService(gameApi, emptyWorld()),
			ConsumableCatalog.Empty,
			MaterialCostEstimator(gameApi),
			emptyWorld(),
			CraftService(gameApi),
		)
		val aerith = sampleCharacter(name = "Aerith").copy(inventoryMaxItems = capacity)
		val planner = mock(AlchemistLevelPlanner::class.java)
		doReturn(listOf(GrindCandidate("cooked_chicken", 10, 1.0)))
			.`when`(planner).cookChoices(aerith, mapOf("raw_chicken" to 3))
		val taskGear = mock(TaskGearService::class.java)
		doReturn(aerith).`when`(taskGear).equipWisdomGear(aerith)
		val cooked = mutableListOf<Pair<String, Int>>()
		val job = AlchemistCookJob(
			gameApi,
			resourceProduction(gameApi),
			stock,
			MaterialCrafter { character, code, quantity ->
				cooked += code to quantity
				character
			},
			CraftService(gameApi),
			planner,
			taskGear,
			BankService(gameApi, PassthroughBankState(gameApi)),
			HuntFallback { it },
		)

		job.pass("Aerith")

		assertEquals(
			listOf("cooked_chicken" to 3),
			cooked,
			"the 3 banked chickens are cooked in one batch for XP and food",
		)
		assertEquals(
			listOf("characters/Aerith", "my/bank/items", "items/cooked_chicken"),
			requests.map { it.first },
			"the pass ends after cooking: no potion/food stock trip, no gathering",
		)
	}

	@Test
	fun `the cook rotates every payable recipe instead of repeating the first`() = runTest {
		capacity = 100
		val banked = mapOf("raw_chicken" to 200, "gudgeon" to 150)
		val (gameApi, _) = script(
			name = "Aerith",
			resource = "sunflower_field",
			product = null,
			drop = "sunflower",
			recipe = null,
			bankStock = banked,
			catalog = mapOf(
				"cooked_chicken" to food("cooked_chicken", "raw_chicken"),
				"cooked_gudgeon" to food("cooked_gudgeon", "gudgeon"),
			),
		)
		val stock = ConsumableStockService(
			BankService(gameApi, PassthroughBankState(gameApi)),
			MovementService(gameApi, emptyWorld()),
			ConsumableCatalog.Empty,
			MaterialCostEstimator(gameApi),
			emptyWorld(),
			CraftService(gameApi),
		)
		val aerith = sampleCharacter(name = "Aerith").copy(inventoryMaxItems = capacity)
		val planner = mock(AlchemistLevelPlanner::class.java)
		doReturn(listOf(GrindCandidate("cooked_chicken", 10, 1.0), GrindCandidate("cooked_gudgeon", 5, 1.0)))
			.`when`(planner).cookChoices(aerith, banked)
		val taskGear = mock(TaskGearService::class.java)
		doReturn(aerith).`when`(taskGear).equipWisdomGear(aerith)
		val cooked = mutableListOf<Pair<String, Int>>()
		val job = AlchemistCookJob(
			gameApi,
			resourceProduction(gameApi),
			stock,
			MaterialCrafter { character, code, quantity ->
				cooked += code to quantity
				character
			},
			CraftService(gameApi),
			planner,
			taskGear,
			BankService(gameApi, PassthroughBankState(gameApi)),
			HuntFallback { it },
		)

		job.pass("Aerith")
		job.pass("Aerith")

		assertEquals(
			listOf(
				"cooked_chicken" to InventoryFill.target(aerith),
				"cooked_gudgeon" to InventoryFill.target(aerith),
			),
			cooked,
			"the second pass cooks the recipe the first did not: the rotation drains every pile, " +
				"each in one bank-bounded, bag-sized batch",
		)
	}

	@Test
	fun `the woodworker starter targets ash trees and ash planks`() {
		assertEquals("ash_tree", WoodworkerJob.SPEC.resource)
		assertEquals("ash_plank", WoodworkerJob.SPEC.product)
		// Same code path as the miner (ash_wood -> ash_plank at the
		// woodcutting workshop), scripted end-to-end there.
	}

	// --- fixtures ---

	private fun kepo(name: String, inventory: List<InventorySlot>) =
		sampleCharacter(name = name, inventory = inventory).copy(inventoryMaxItems = capacity)

	/** Places [character] on [tile]; every scripted character carries the test's 2-slot bag. */
	private fun at(tile: GameMap, character: Character) =
		character.copy(x = tile.x, y = tile.y, mapId = tile.mapId, inventoryMaxItems = capacity)

	private fun tile(x: Int, y: Int, mapId: Int, name: String, skin: String) = GameMap(
		mapId = mapId,
		name = name,
		skin = skin,
		x = x,
		y = y,
		layer = com.tellenn.artifacts.api.model.shared.MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-02T00:00:00Z",
		expiration = "2026-12-02T00:00:01Z",
	)
}
