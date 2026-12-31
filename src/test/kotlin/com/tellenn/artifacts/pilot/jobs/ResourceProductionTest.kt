package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.CraftingRequest
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.MoveRequest
import com.tellenn.artifacts.api.model.action.SkillActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.Drop
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.shared.SkillDetails
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.services.BankErrand
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CraftPlanner
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.CraftingBenchmark
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.GatheringService
import com.tellenn.artifacts.services.HuntFallback
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.RecyclingService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourceProductionTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val capacity = 5

	private val ashTree = tile(2, 0, 2, "Ash tree", "ash_tree")
	private val workshop = tile(10, 0, 3, "Woodcutting workshop", "workshop")
	private val bank = tile(4, 5, 271, "Bank", "bank")

	private val ashPlank = Item(
		name = "Ash Plank",
		code = "ash_plank",
		level = 1,
		type = "resource",
		subtype = "plank",
		description = "A scripted product.",
		tradeable = true,
		craft = Craft(skill = CraftSkill.WOODCUTTING, level = 1, items = listOf(SimpleItem("ash_wood", 1))),
	)

	private val ashWood = ashPlank.copy(name = "Ash Wood", code = "ash_wood", subtype = "wood", craft = null)

	private val sprucePlank = Item(
		name = "Spruce Plank",
		code = "spruce_plank",
		level = 10,
		type = "resource",
		subtype = "plank",
		description = "A scripted product.",
		tradeable = true,
		craft = Craft(skill = CraftSkill.WOODCUTTING, level = 10, items = listOf(SimpleItem("spruce_wood", 1))),
	)

	private val spruceWood = sprucePlank.copy(name = "Spruce Wood", code = "spruce_wood", subtype = "wood", craft = null)

	private val hardwoodPlank = Item(
		name = "Hardwood Plank",
		code = "hardwood_plank",
		level = 20,
		type = "resource",
		subtype = "plank",
		description = "A scripted product.",
		tradeable = true,
		craft = Craft(
			skill = CraftSkill.WOODCUTTING,
			level = 20,
			items = listOf(SimpleItem("ash_wood", 1), SimpleItem("birch_wood", 1)),
		),
	)

	private val birchWood = hardwoodPlank.copy(name = "Birch Wood", code = "birch_wood", subtype = "wood", craft = null)

	/**
	 * An event-only tree: its wood exists only while the event window is open,
	 * and the world exposes no tile for it outside the window.
	 */
	private val strangeTree = Resource(
		name = "Strange Tree",
		code = "strange_tree",
		skill = GatheringSkill.WOODCUTTING,
		level = 1,
		drops = listOf(DropRate(code = "strange_wood", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private val strangePlank = Item(
		name = "Strange Plank",
		code = "strange_plank",
		level = 1,
		type = "resource",
		subtype = "plank",
		description = "A scripted product.",
		tradeable = true,
		// The event wood comes first: a pass that cannot gather it stops before
		// touching the always-there ash.
		craft = Craft(
			skill = CraftSkill.WOODCUTTING,
			level = 1,
			items = listOf(SimpleItem("strange_wood", 1), SimpleItem("ash_wood", 1)),
		),
	)

	private val strangeWood = strangePlank.copy(name = "Strange Wood", code = "strange_wood", subtype = "wood", craft = null)

	/** A plain second wood of the same trade: a chunk of it is always servable. */
	private val yewTree = Resource(
		name = "Yew Tree",
		code = "yew_tree",
		skill = GatheringSkill.WOODCUTTING,
		level = 1,
		drops = listOf(DropRate(code = "yew_wood", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private val ashTreeResource = Resource(
		name = "Ash Tree",
		code = "ash_tree",
		skill = GatheringSkill.WOODCUTTING,
		level = 1,
		drops = listOf(DropRate(code = "ash_wood", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private val spruceTree = Resource(
		name = "Spruce Tree",
		code = "spruce_tree",
		skill = GatheringSkill.WOODCUTTING,
		level = 10,
		drops = listOf(DropRate(code = "spruce_wood", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private val birchTree = Resource(
		name = "Birch Tree",
		code = "birch_tree",
		skill = GatheringSkill.WOODCUTTING,
		level = 20,
		drops = listOf(DropRate(code = "birch_wood", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private val adamantiteRocks = Resource(
		name = "Adamantite Rocks",
		code = "adamantite_rocks",
		skill = GatheringSkill.MINING,
		level = 1,
		drops = listOf(DropRate(code = "adamantite_ore", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	/**
	 * The scripted game with REAL state: the bank grows with every deposit,
	 * so the chunk progress counting sees its own work land.
	 */
	private val hunts = mutableListOf<String>()

	private data class Scripted(
		val production: ResourceProduction,
		val pool: WorkPool,
		val requests: MutableList<String>,
		val bank: MutableMap<String, Int>,
		val crafts: MutableList<String>,
		val visited: MutableList<String>,
	)

	private fun script(
		initialBank: Map<String, Int> = emptyMap(),
		craftingLevel: Int = 1,
		resourceLevel: Int = 1,
		failNextWithdraw: Boolean = false,
		woodcuttingLevel: Int = 1,
		characterLevel: Int = 1,
		extraTrees: List<Resource> = emptyList(),
		extraItems: List<Item> = emptyList(),
		initialCarrying: List<InventorySlot> = emptyList(),
		/** Content codes the world exposes no tiles for — an event resource whose window closed. */
		missingTiles: MutableSet<String> = mutableSetOf(),
	): Scripted {
		val requests = mutableListOf<String>()
		val crafts = mutableListOf<String>()
		val visited = mutableListOf<String>()
		val bankStock = initialBank.toMutableMap()
		var withdrawFails = failNextWithdraw
		val treeResource = ashTreeResource.copy(level = resourceLevel)
		val treeResources = listOf(treeResource) + extraTrees
		val treeTiles = listOf(ashTree) +
			extraTrees.mapIndexed { i, tree -> tile(20 + i * 10, 0, 100 + i, tree.name, tree.code) }
		val knownTiles = treeTiles + listOf(workshop, bank)
		val dropAt = treeResources.zip(treeTiles).associate { (tree, tile) -> tile to tree.drops.first().code }
		val catalog = listOf(ashPlank) + extraItems
		val itemsByCode = (catalog + ashWood).associateBy { it.code }
		var at: GameMap = ashTree
		var carrying: List<InventorySlot> = initialCarrying
		val pool = WorkPool()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path
			when {
				path == "characters/Kepo" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(kepo(carrying, woodcuttingLevel, characterLevel)),
					),
				)

				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(
							data = bankStock.entries.map { SimpleItem(it.key, it.value) },
							total = bankStock.size,
							page = 1,
							size = 100,
							pages = 1,
						),
					),
				)

				path == "resources" -> {
					val drop = request.url.parameters["drop"]
					val matching = (treeResources + adamantiteRocks).filter { resource ->
						drop == null || resource.drops.any { it.code == drop }
					}
					respond(
						json.encodeToString(
							DataPage.serializer(Resource.serializer()),
							DataPage(data = matching, total = matching.size, page = 1, size = 1, pages = 1),
						),
					)
				}

				path == "items" -> respond(
					json.encodeToString(
						DataPage.serializer(Item.serializer()),
						DataPage(data = catalog, total = catalog.size, page = 1, size = 100, pages = 1),
					),
				)

				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					val found = itemsByCode[code] ?: error("unexpected item: $code")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Item.serializer()),
							GameEnvelope(found),
						),
					)
				}

				path == "maps" -> when {
					request.url.parameters["content_type"] == "workshop" -> respond(page(workshop))
					request.url.parameters["content_type"] == "bank" -> respond(page(bank))
					request.url.parameters["content_code"] != null -> when {
						// An event resource whose window closed: the world exposes no
						// tile for it — an empty page, like the live API answers.
						request.url.parameters["content_code"] in missingTiles -> respond(page())
						else -> respond(
							page(
								knownTiles.firstOrNull { it.skin == request.url.parameters["content_code"] }
									?: error("no tile hosts ${request.url.parameters["content_code"]}"),
							),
						)
					}
					else -> error("unexpected maps query: ${request.url.parameters}")
				}

				path == "my/Kepo/action/move" -> {
					val moved = json.decodeFromString(MoveRequest.serializer(), body!!)
					at = knownTiles.firstOrNull {
						it.x == moved.x && it.y == moved.y && (moved.mapId == null || it.mapId == moved.mapId)
					} ?: at
					visited += at.skin
					// The bank flows assume a 20-unit bag; the work position keeps
					// the test's 5-unit bag so gathering stops at 80%.
					val maxItems = if (at == bank) 20 else capacity
					respond(
						json.encodeToString(
							GameEnvelope.serializer(MoveActionData.serializer()),
							GameEnvelope(
								MoveActionData(cooldown(), destination = at, path = emptyList(), character = kepo(carrying, woodcuttingLevel, characterLevel).copy(inventoryMaxItems = maxItems)),
							),
						),
					)
				}

				path == "my/Kepo/action/bank/withdraw/item" -> {
					if (withdrawFails) {
						// Another character consumed the stock between the read
						// and this withdrawal: the game answers 478.
						withdrawFails = false
						respond(
							"""{"error":{"code":478,"message":"Missing required item(s)."}}""",
							HttpStatusCode(478, "Missing required item(s)."),
						)
					} else {
						json.decodeFromString(ListSerializer(SimpleItem.serializer()), body!!)
							.forEach { withdrawn ->
								bankStock.merge(withdrawn.code, -withdrawn.quantity, Int::plus)
								carrying = carrying + InventorySlot(
									slot = carrying.size,
									code = withdrawn.code,
									quantity = withdrawn.quantity,
								)
							}
						respond(
							json.encodeToString(
								GameEnvelope.serializer(BankItemActionData.serializer()),
								GameEnvelope(
									BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = kepo(carrying, woodcuttingLevel, characterLevel)),
								),
							),
						)
					}
				}

				path == "my/Kepo/action/gathering" -> {
					val drop = dropAt[at] ?: error("gathering off a tile that drops nothing: ${at.skin}")
					carrying = carrying + InventorySlot(slot = carrying.size, code = drop, quantity = 1)
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = cooldown(),
									details = SkillDetails(xp = 1, items = listOf(Drop(code = drop, quantity = 1))),
									character = kepo(carrying, woodcuttingLevel, characterLevel),
								),
							),
						),
					)
				}

				path == "my/Kepo/action/crafting" -> {
					val crafted = json.decodeFromString(CraftingRequest.serializer(), body!!)
					crafts += crafted.code
					// The craft consumes the materials and yields the product.
					carrying = listOf(InventorySlot(slot = 0, code = crafted.code, quantity = crafted.quantity))
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = cooldown(),
									details = SkillDetails(xp = 1, items = listOf(Drop(code = crafted.code, quantity = crafted.quantity))),
									character = kepo(carrying, woodcuttingLevel, characterLevel),
								),
							),
						),
					)
				}

				path == "my/Kepo/action/bank/deposit/item" -> {
					json.decodeFromString(ListSerializer(SimpleItem.serializer()), body!!)
						.forEach { deposited -> bankStock.merge(deposited.code, deposited.quantity, Int::plus) }
					carrying = emptyList()
					respond(
						json.encodeToString(
							GameEnvelope.serializer(BankItemActionData.serializer()),
							GameEnvelope(
								BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = kepo(emptyList(), woodcuttingLevel, characterLevel)),
							),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val movement = MovementService(gameApi, emptyWorld())
		val bankService = BankService(gameApi, PassthroughBankState(gameApi))
		val production = ProductionService(
			movement,
			GatheringService(gameApi),
			bankService,
			BankErrand(movement, bankService),
			CraftService(gameApi),
			RecyclingService(gameApi),
		)
		val costs = MaterialCostEstimator(gameApi)
		val craftService = CraftService(gameApi)
		val deferred = DeferredResources()
		val resourceProduction = ResourceProduction(
			gameApi,
			movement,
			production,
			craftService,
			TaskGearService(gameApi, movement, bankService, EquipmentService(gameApi)),
			costs,
			bankService,
			CraftingBenchmark { craftingLevel },
			HuntFallback { character -> hunts += character.name; character },
			CraftPlanner(gameApi, costs),
			PoolServe(movement, production, craftService, costs, bankService, BankErrand(movement, bankService), pool, deferred),
			deferred,
		)
		return Scripted(resourceProduction, pool, requests, bankStock, crafts, visited)
	}

	private val defaultSpec = ResourceProduction.Spec(
		resource = "ash_tree",
		skill = GatheringSkill.WOODCUTTING,
		product = "ash_plank",
	)

	@Test
	fun `a claimed chunk is locked and worked one bag at a time`() = runTest {
		val (production, pool, requests) = script()
		pool.queueWork("Renoir", "ash_plank", 5)

		production.pass("Kepo", defaultSpec)

		assertEquals(
			listOf(
				"characters/Kepo",
				"my/bank/items", // the equip re-check
				// the claim's spec is the default one — the requested item IS this gatherer's product
				"items/ash_plank", // the recipe: size the craft batch
				"resources", // the material's gather tile
				"maps",
				"my/Kepo/action/move",
				// the batch's materials fit under the unload threshold: 4 wood for 4 planks
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/crafting",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
			),
			requests,
		)
		val locked = pool.lockedBy("Kepo")
		assertEquals(ChunkState.LOCKED, locked?.state, "the lock persists after the pass")
		assertEquals(4, locked?.banked, "one bag (4 slots, 80% of 5) banked toward the 5-unit chunk")
	}

	@Test
	fun `a pass reports the high-level objective it runs`() = runTest {
		val (production, pool, _) = script()
		pool.queueWork("Renoir", "ash_plank", 5)
		val said = mutableListOf<String>()

		production.pass("Kepo", defaultSpec, PassObjective { said += it })

		assertEquals("Je récolte ash_plank pour Renoir", said.first())
	}

	@Test
	fun `a bank refinement reports what it crafts`() = runTest {
		val (production, _, _) = script(initialBank = mapOf("ash_wood" to 3))
		val said = mutableListOf<String>()

		production.pass("Kepo", defaultSpec, PassObjective { said += it })

		assertEquals("Je fabrique ash_plank depuis la banque", said.first())
	}

	@Test
	fun `hunting to catch up reports the task`() = runTest {
		val (production, _, _) = script(craftingLevel = 15)
		val said = mutableListOf<String>()

		production.pass("Kepo", defaultSpec, PassObjective { said += it })

		assertEquals("Je fais une tâche pour rattraper mon niveau", said.first())
	}

	@Test
	fun `a chunk spans passes and completes when its quantity is banked`() = runTest {
		val (production, pool, requests) = script()
		pool.queueWork("Renoir", "ash_plank", 8)

		production.pass("Kepo", defaultSpec)
		assertEquals(4, pool.lockedBy("Kepo")?.banked)

		production.pass("Kepo", defaultSpec)

		assertNull(pool.lockedBy("Kepo"), "8 units banked over two bags — the chunk completed and released")
		assertEquals(emptyList(), pool.queue())
		assertEquals(2, requests.count { it == "my/Kepo/action/crafting" }, "one craft per bag-pass")
	}

	@Test
	fun `a small chunk gathers only its need, not a bag`() = runTest {
		val scripted = script()
		scripted.pool.queueWork("Renoir", "ash_wood", 3)

		scripted.production.pass("Kepo", defaultSpec)

		assertEquals(
			3,
			scripted.requests.count { it == "my/Kepo/action/gathering" },
			"3 units needed, 3 gathered — not the bag's 80%",
		)
		assertNull(scripted.pool.lockedBy("Kepo"))
		assertEquals(3, scripted.bank["ash_wood"])
	}

	@Test
	fun `carried units count toward the chunk`() = runTest {
		val scripted = script(initialCarrying = listOf(InventorySlot(slot = 0, code = "ash_wood", quantity = 2)))
		scripted.pool.queueWork("Renoir", "ash_wood", 5)

		scripted.production.pass("Kepo", defaultSpec)

		assertEquals(
			3,
			scripted.requests.count { it == "my/Kepo/action/gathering" },
			"2 units already in the bag: only 3 more are gathered",
		)
		assertNull(scripted.pool.lockedBy("Kepo"))
		assertEquals(5, scripted.bank["ash_wood"])
	}

	@Test
	fun `a chunk already covered by carried units banks without gathering`() = runTest {
		val scripted = script(initialCarrying = listOf(InventorySlot(slot = 0, code = "ash_wood", quantity = 4)))
		scripted.pool.queueWork("Renoir", "ash_wood", 3)

		scripted.production.pass("Kepo", defaultSpec)

		assertEquals(
			0,
			scripted.requests.count { it == "my/Kepo/action/gathering" },
			"the bag already covers the need: no gather action at all",
		)
		assertNull(scripted.pool.lockedBy("Kepo"))
		assertEquals(4, scripted.bank["ash_wood"], "everything is banked, the surplus included")
	}

	@Test
	fun `a crafted chunk caps its crafts at the remaining product units`() = runTest {
		val scripted = script()
		scripted.pool.queueWork("Renoir", "ash_plank", 2)

		scripted.production.pass("Kepo", defaultSpec)

		assertNull(scripted.pool.lockedBy("Kepo"), "2 planks complete the 2-unit chunk in one pass")
		assertEquals(2, scripted.bank["ash_plank"])
		assertEquals(
			2,
			scripted.requests.count { it == "my/Kepo/action/gathering" },
			"only the 2 wood the 2 planks need, not a bag",
		)
	}

	@Test
	fun `a locked chunk whose event resource vanished is released and deferred, not fatal`() = runTest {
		// The production shape: a chunk of an event product is worked while the
		// event window is open; the window closes between two passes, and the
		// world no longer exposes the event resource's tiles.
		val eventGone = mutableSetOf<String>()
		val scripted = script(
			missingTiles = eventGone,
			extraTrees = listOf(strangeTree),
			extraItems = listOf(strangePlank, strangeWood),
			initialBank = mapOf("strange_wood" to 6, "ash_wood" to 6),
		)
		scripted.pool.queueWork("Renoir", "strange_plank", 5)
		val spec = ResourceProduction.Spec(resource = "ash_tree", skill = GatheringSkill.WOODCUTTING, product = "strange_plank")

		scripted.production.pass("Kepo", spec)
		val locked = scripted.pool.lockedBy("Kepo")
		assertEquals(ChunkState.LOCKED, locked?.state, "the window is open: the chunk is locked with progress")
		assertEquals(2, locked?.banked, "one bag-sized batch of 2 planks was banked")

		eventGone += "strange_tree" // the window closes: no strange_tree tiles anywhere

		val said = mutableListOf<String>()
		scripted.production.pass("Kepo", spec, PassObjective { said += it })

		val chunk = scripted.pool.queue().single()
		assertEquals(ChunkState.OPEN, chunk.state, "the lock is released: the chunk is unclaimed, not orphaned")
		assertNull(chunk.claimedBy)
		assertNull(scripted.pool.lockedBy("Kepo"))
		assertEquals(2, chunk.banked, "the progress banked before the window closed is kept")
		assertEquals(
			"Je fabrique strange_plank depuis la banque",
			said.last(),
			"serveChunk returned false: the pass fell through to its bank refinement",
		)
	}

	@Test
	fun `a later pass does not re-claim a deferred chunk while its resource is still missing`() = runTest {
		val scripted = script(
			missingTiles = mutableSetOf("strange_tree"),
			extraTrees = listOf(strangeTree, yewTree),
			extraItems = listOf(strangePlank, strangeWood),
			initialBank = mapOf("strange_wood" to 6, "ash_wood" to 6),
		)
		scripted.pool.queueWork("Renoir", "strange_plank", 5)
		val spec = ResourceProduction.Spec(resource = "ash_tree", skill = GatheringSkill.WOODCUTTING, product = "strange_plank")

		scripted.production.pass("Kepo", spec) // defers: the lock is released, "strange_tree" remembered

		// A servable chunk of the same trade appears: the next pass must claim
		// and work it, never re-claiming the deferred chunk only to release it
		// again every pass.
		scripted.pool.queueWork("Renoir", "yew_wood", 2)
		val said = mutableListOf<String>()
		scripted.production.pass("Kepo", spec, PassObjective { said += it })

		assertEquals("Je récolte yew_wood pour Renoir", said.single(), "the servable chunk is claimed and worked")
		val left = scripted.pool.queue().single()
		assertEquals("strange_plank", left.itemCode, "the deferred chunk is still waiting, untouched")
		assertEquals(ChunkState.OPEN, left.state)
		assertNull(left.claimedBy, "no claim-release churn while the resource is gone")
		assertEquals(2, scripted.bank["yew_wood"], "the yew chunk was served to completion")
	}

	@Test
	fun `a crafted chunk whose materials all have tiles is served as before`() = runTest {
		val scripted = script(
			extraTrees = listOf(strangeTree),
			extraItems = listOf(strangePlank, strangeWood),
		)
		scripted.pool.queueWork("Renoir", "strange_plank", 2)
		val spec = ResourceProduction.Spec(resource = "ash_tree", skill = GatheringSkill.WOODCUTTING, product = "strange_plank")

		scripted.production.pass("Kepo", spec)

		assertEquals(emptyList(), scripted.pool.queue(), "2 planks complete the 2-unit chunk in one pass")
		assertEquals(2, scripted.bank["strange_plank"])
		assertTrue(
			scripted.visited.containsAll(listOf("ash_tree", "strange_tree")),
			"both woods are gathered at their own trees",
		)
	}

	@Test
	fun `a leveling craft whose material's resource has no tiles is skipped, not fatal`() = runTest {
		// The leveling lane of the same bug: the best teaching recipe needs an
		// event material whose window closed.
		val eventPlank = Item(
			name = "Event Plank",
			code = "event_plank",
			level = 10,
			type = "resource",
			subtype = "plank",
			description = "A scripted product.",
			tradeable = true,
			craft = Craft(skill = CraftSkill.WOODCUTTING, level = 10, items = listOf(SimpleItem("strange_wood", 1))),
		)
		val eventWood = eventPlank.copy(name = "Event Wood", code = "event_wood", subtype = "wood", craft = null)
		val scripted = script(
			woodcuttingLevel = 12,
			missingTiles = mutableSetOf("strange_tree"),
			extraTrees = listOf(strangeTree, spruceTree),
			// strangeWood: the rare-chain check of the grind filter reads it.
			extraItems = listOf(eventPlank, eventWood, sprucePlank, spruceWood, strangeWood),
		)
		val said = mutableListOf<String>()

		scripted.production.pass("Kepo", defaultSpec, PassObjective { said += it })

		assertEquals("Je fabrique event_plank pour monter de niveau", said.first(), "ash teaches nothing at 12: the event recipe is the ladder's top")
		assertEquals(
			"Je récolte ash_tree pour fabriquer ash_plank",
			said.last(),
			"the skipped leveling craft falls back to the default gather instead of failing",
		)
		assertEquals(listOf("ash_plank"), scripted.crafts, "the event recipe never crafts: the default product does")

		scripted.production.pass("Kepo", defaultSpec, PassObjective { said += it })

		assertEquals(
			"Je fabrique spruce_plank pour monter de niveau",
			said.last(),
			"the next pass levels through the next recipe, never re-picking the dead one",
		)
		assertEquals(listOf("ash_plank", "spruce_plank"), scripted.crafts)
	}

	@Test
	fun `a bag with no room for even one batch skips the leveling craft and gathers instead`() = runTest {
		// The strict batch maths (owner doctrine, 2026-12-31): the bag already
		// sits on its unload threshold, so no batch of the teaching recipe
		// has room — the old sizing forced one craft's demand anyway. The
		// skip falls back to the default gather exactly like the
		// dead-resource case above.
		val eventPlank = Item(
			name = "Event Plank",
			code = "event_plank",
			level = 10,
			type = "resource",
			subtype = "plank",
			description = "A scripted product.",
			tradeable = true,
			craft = Craft(skill = CraftSkill.WOODCUTTING, level = 10, items = listOf(SimpleItem("strange_wood", 1))),
		)
		val eventWood = eventPlank.copy(name = "Event Wood", code = "event_wood", subtype = "wood", craft = null)
		val scripted = script(
			woodcuttingLevel = 12,
			extraTrees = listOf(strangeTree),
			// strangeWood: the rare-chain check of the grind filter reads it.
			extraItems = listOf(eventPlank, eventWood, strangeWood),
			// Four units of the five-unit bag: the 80% threshold (4) is
			// reached, so no batch of the one-unit recipe has room.
			initialCarrying = listOf(InventorySlot(slot = 0, code = "ash_wood", quantity = 4)),
		)
		val said = mutableListOf<String>()

		scripted.production.pass("Kepo", defaultSpec, PassObjective { said += it })

		assertEquals("Je fabrique event_plank pour monter de niveau", said.first(), "the teaching recipe is picked and announced")
		assertEquals(
			"Je récolte ash_tree pour fabriquer ash_plank",
			said.last(),
			"a bag with no room for one batch skips the leveling craft and falls back to the default gather",
		)
		assertEquals(
			listOf("ash_plank"),
			scripted.crafts,
			"the leveling recipe never crafts: the carried wood becomes the default product",
		)
		assertEquals(4, scripted.bank["ash_plank"], "the default product lands in the bank")
	}

	@Test
	fun `a gatherer tries its own trade before another skill's chunk`() = runTest {
		val (production, pool, _) = script()
		pool.queueWork("Renoir", "adamantite_ore", 2) // mining, first in pool order
		pool.queueWork("Renoir", "ash_wood", 2) // woodcutting, Kepo's own trade

		production.pass("Kepo", defaultSpec)

		val left = pool.queue().single()
		assertEquals("adamantite_ore", left.itemCode, "the other trade's chunk is still waiting")
		assertEquals(ChunkState.OPEN, left.state)
		assertNull(pool.lockedBy("Kepo"), "the wood worker served and completed the wood chunk first")
	}

	@Test
	fun `a monster-drop chunk is left to the fighter and answered with the default pass`() = runTest {
		val (production, pool, requests) = script()
		pool.queueWork("Renoir", "chicken_wing", 2)

		production.pass("Kepo", defaultSpec)

		assertEquals(
			listOf(
				"characters/Kepo",
				"my/bank/items", // the equip re-check
				"resources", // the pool scan: nothing drops a chicken wing, so the fighter's chunk is left alone
				// the pass falls back to the default: nothing banked to refine
				"my/bank/items",
				"items/ash_plank", // the level check: still teaches at level 1
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"my/Kepo/action/gathering",
				"items/ash_plank",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/crafting",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
			),
			requests,
		)
		assertEquals(1, pool.queue().size, "the chunk stays OPEN for whoever can serve it")
		assertEquals(ChunkState.OPEN, pool.queue().single().state)
	}

	@Test
	fun `banked raw materials are refined before gathering more`() = runTest {
		val (production, _, requests) = script(initialBank = mapOf("ash_wood" to 3))

		production.pass("Kepo", defaultSpec)

		assertEquals(0, requests.count { it == "my/Kepo/action/gathering" }, "the bank already holds the wood")
		assertEquals(1, requests.count { it == "my/Kepo/action/crafting" }, "one bounded batch is refined")
		assertEquals(1, requests.count { it == "my/Kepo/action/bank/withdraw/item" }, "the wood comes from the bank, not the tree")
		assertTrue(requests.contains("my/Kepo/action/bank/deposit/item"), "the planks are banked")
	}

	@Test
	fun `the refine batch never withdraws more than the bag holds`() = runTest {
		val scripted = script(initialBank = mapOf("ash_wood" to 12))

		scripted.production.pass("Kepo", defaultSpec)

		assertEquals(
			mapOf("ash_wood" to 7, "ash_plank" to 5),
			scripted.bank,
			"one 5-unit bag refines 5 planks; the 7 leftover wood stay banked for the next pass",
		)
	}

	@Test
	fun `a withdrawal that lost a bank race falls back to gathering instead of failing the pass`() = runTest {
		val scripted = script(initialBank = mapOf("ash_wood" to 3), failNextWithdraw = true)
		val said = mutableListOf<String>()

		scripted.production.pass("Kepo", defaultSpec, PassObjective { said += it })

		assertTrue(
			scripted.requests.contains("my/Kepo/action/gathering"),
			"the lost withdrawal must not idle the pass for 10 minutes",
		)
		assertEquals(
			"Je récolte ash_tree pour fabriquer ash_plank",
			said.last(),
			"the pass recovers into its default gather",
		)
		assertEquals(3, scripted.bank["ash_wood"], "the failed withdrawal took nothing from the bank")
	}

	@Test
	fun `a chunk the character cannot gather yet stays open`() = runTest {
		val (production, pool, requests) = script(resourceLevel = 5)
		pool.queueWork("Renoir", "ash_wood", 2)

		production.pass("Kepo", defaultSpec)

		assertNull(pool.lockedBy("Kepo"), "the skill gate must not claim what it cannot gather")
		assertEquals(1, pool.queue().size, "the chunk stays OPEN for its expiry instead of being dropped")
		assertTrue(requests.contains("my/Kepo/action/gathering"), "the pass falls back to the default gathering")
	}

	@Test
	fun `five levels behind the crafter, the gatherer hunts instead of levelling`() = runTest {
		val (production, _, requests) = script(craftingLevel = 15)

		production.pass("Kepo", defaultSpec)

		assertEquals(listOf("Kepo"), hunts, "the hunt fallback runs once")
		assertTrue(requests.none { it.startsWith("my/Kepo/action/gathering") }, "no gathering while hunting")
		assertTrue(requests.none { it.startsWith("my/Kepo/action/crafting") }, "no crafting while hunting")
	}

	@Test
	fun `the hunt rule needs a full five-level gap`() = runTest {
		val (fourUnder, _, requests) = script(craftingLevel = 5) // character level 1 vs benchmark 5
		fourUnder.pass("Kepo", defaultSpec)
		assertTrue(hunts.isEmpty(), "a four-level gap still levels the job")
		assertTrue(requests.contains("my/Kepo/action/gathering"))

		val (fiveUnder, _, _) = script(craftingLevel = 6)
		fiveUnder.pass("Kepo", defaultSpec)
		assertEquals(listOf("Kepo"), hunts, "exactly five levels under hunts")
	}

	@Test
	fun `the hunt gap reads the character level, not the job skill`() = runTest {
		val (trained, _, _) = script(craftingLevel = 13, woodcuttingLevel = 1, characterLevel = 10)
		trained.pass("Kepo", defaultSpec)
		assertTrue(hunts.isEmpty(), "three levels behind the crafter: no hunt, whatever the job skill")

		val (green, _, _) = script(craftingLevel = 13, woodcuttingLevel = 1, characterLevel = 5)
		green.pass("Kepo", defaultSpec)
		assertEquals(listOf("Kepo"), hunts, "eight levels behind: one task pass levels the character")
	}

	@Test
	fun `past the teaching window the woodworker crafts the next plank instead of the dead loop`() = runTest {
		val scripted = script(
			woodcuttingLevel = 12,
			extraTrees = listOf(spruceTree),
			extraItems = listOf(sprucePlank, spruceWood),
		)
		val said = mutableListOf<String>()

		scripted.production.pass("Kepo", defaultSpec, PassObjective { said += it })

		assertEquals("Je fabrique spruce_plank pour monter de niveau", said.first())
		assertEquals(listOf("spruce_plank"), scripted.crafts, "ash_plank teaches nothing at 12: spruce is sawed")
		assertEquals(4, scripted.bank["spruce_plank"], "the batch is crafted and banked")
		assertTrue(scripted.visited.contains("spruce_tree"), "the wood comes from the spruce tree")
	}

	@Test
	fun `a multi-material leveling recipe gathers every wood it needs`() = runTest {
		val scripted = script(
			woodcuttingLevel = 21,
			extraTrees = listOf(spruceTree, birchTree),
			extraItems = listOf(sprucePlank, spruceWood, hardwoodPlank, birchWood),
		)

		scripted.production.pass("Kepo", defaultSpec)

		assertEquals(listOf("hardwood_plank"), scripted.crafts, "spruce is dead at 21: the birch-and-ash recipe is next")
		assertEquals(2, scripted.bank["hardwood_plank"], "two crafts fit the bag")
		assertTrue(
			scripted.visited.containsAll(listOf("ash_tree", "birch_tree")),
			"both woods are gathered at their own trees before the craft",
		)
	}

	@Test
	fun `with no gatherable upgrade the default product still runs`() = runTest {
		val scripted = script(
			woodcuttingLevel = 12,
			extraTrees = listOf(spruceTree.copy(level = 50)),
			extraItems = listOf(sprucePlank, spruceWood),
		)

		scripted.production.pass("Kepo", defaultSpec)

		assertEquals(
			listOf("ash_plank"),
			scripted.crafts,
			"nothing better is reachable: the default pass keeps the crew's planks coming",
		)
	}

	// --- fixtures ---

	private fun kepo(inventory: List<InventorySlot>, woodcuttingLevel: Int = 1, characterLevel: Int = 1) =
		sampleCharacter(name = "Kepo", inventory = inventory)
			.copy(inventoryMaxItems = capacity, woodcuttingLevel = woodcuttingLevel, level = characterLevel)

	private fun tile(x: Int, y: Int, mapId: Int, name: String, skin: String) = GameMap(
		mapId = mapId,
		name = name,
		skin = skin,
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun page(vararg tiles: GameMap) = json.encodeToString(
		DataPage.serializer(GameMap.serializer()),
		DataPage(data = tiles.toList(), total = tiles.size, page = 1, size = 100, pages = 1),
	)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-07T00:00:00Z",
		expiration = "2026-12-07T00:00:01Z",
	)
}
