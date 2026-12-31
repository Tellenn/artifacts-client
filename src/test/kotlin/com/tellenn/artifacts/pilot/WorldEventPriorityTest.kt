package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.MoveRequest
import com.tellenn.artifacts.api.model.bank.BankGoldActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.bank.DepositWithdrawGoldRequest
import com.tellenn.artifacts.api.model.bank.Gold
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.event.ActiveEvent
import com.tellenn.artifacts.api.model.event.Event
import com.tellenn.artifacts.api.model.event.EventContent
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.map.MapContent
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.map.MapInteraction
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.npc.NPC
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.npc.NPCType
import com.tellenn.artifacts.api.model.npc.NpcItemTransaction
import com.tellenn.artifacts.api.model.npc.NpcMerchantBuyRequest
import com.tellenn.artifacts.api.model.npc.NpcTransactionActionData
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.realtime.ActiveEventState
import com.tellenn.artifacts.services.BankErrand
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CombatService
import com.tellenn.artifacts.services.CraftPlanner
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.GatheringService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.services.MerchantTradingService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.RecyclingService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.support.FakeWorldGraph
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import com.tellenn.artifacts.world.WorldGraph
import com.tellenn.artifacts.world.WorldGraphProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorldEventPriorityTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val kepo = sampleCharacter(name = "Kepo")
	private val tellenn = sampleCharacter(name = "Tellenn")
	private val cloud = sampleCharacter(name = "Cloud")
	private val renoir = sampleCharacter(name = "Renoir")

	private val ashEvent = eventDefinition("ash_event", MapContentType.RESOURCE, "ash_tree")
	private val chickenEvent = eventDefinition("chicken_event", MapContentType.MONSTER, "chicken")
	private val merchantEvent = eventDefinition("merchant_event", MapContentType.NPC, "merchant")

	private val eventTile = tile(mapId = 271)
	private val bankTile = tile(mapId = 272, x = 5, y = 5, skin = "bank").copy(
		interactions = MapInteraction(content = MapContent(type = MapContentType.BANK, code = "bank")),
	)
	private val ashResource = resource("ash_tree", GatheringSkill.WOODCUTTING, level = 1)
	private val chicken = monster()
	private val merchant = NPC(name = "Merchant", code = "merchant", description = "Trades.", type = NPCType.MERCHANT)

	/** Every request the last [api] served, as path to body. */
	private val requests = mutableListOf<Pair<String, String?>>()

	@Test
	fun `a gathering event goes to the gatherer whose skill matches`() = runTest {
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("ash_event", eventTile))) }
		val service = service(api(listOf(kepo, tellenn), listOf(ashEvent), resources = listOf(ashResource)), active)

		val task = service.taskFor("Kepo")

		assertTrue(task is WorldEventPriority.EventTask.Gather, "woodcutting event, woodworker: $task")
		assertEquals("ash_tree", (task as WorldEventPriority.EventTask.Gather).resource.code)
		assertNull(service.taskFor("Tellenn"), "the miner does not gather wood")
	}

	@Test
	fun `a gathering event below the gatherer's level is skipped`() = runTest {
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("ash_event", eventTile))) }
		val highLevel = resource("ash_tree", GatheringSkill.WOODCUTTING, level = 9)
		val service = service(api(listOf(kepo), listOf(ashEvent), resources = listOf(highLevel)), active)

		assertNull(service.taskFor("Kepo"), "woodcutting 1 cannot gather a level-9 resource")
	}

	@Test
	fun `a fighting event goes to the fighter only when the gate passes`() = runTest {
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("chicken_event", eventTile))) }

		val weak = service(api(listOf(cloud), listOf(chickenEvent), monsters = listOf(chicken)), active)
		assertNull(weak.taskFor("Cloud"), "no attack, no wins — the event is not attempted")

		val strongCloud = cloud.copy(attackFire = 100, initiative = 10)
		val strong = service(api(listOf(strongCloud), listOf(chickenEvent), monsters = listOf(chicken)), active)
		assertTrue(
			strong.taskFor("Cloud") is WorldEventPriority.EventTask.Fight,
			"a one-shot kill clears the >= 90% gate",
		)
	}

	@Test
	fun `the higher-level event wins`() = runTest {
		val oakEvent = eventDefinition("oak_event", MapContentType.RESOURCE, "oak_tree")
		val active = ActiveEventState().apply {
			replaceAll(listOf(activeEvent("ash_event", eventTile), activeEvent("oak_event", eventTile)))
		}
		val skilled = kepo.copy(woodcuttingLevel = 10)
		val api = api(
			listOf(skilled),
			listOf(ashEvent, oakEvent),
			resources = listOf(ashResource, resource("oak_tree", GatheringSkill.WOODCUTTING, level = 5)),
		)

		val task = service(api, active).taskFor("Kepo")

		assertEquals(
			"oak_tree",
			(task as WorldEventPriority.EventTask.Gather).resource.code,
			"among servable events, the higher level is the better one",
		)
	}

	@Test
	fun `an event with less than a minute left is dropped`() = runTest {
		val now = Instant.parse("2026-12-07T00:00:00Z")
		val active = ActiveEventState().apply {
			replaceAll(listOf(activeEvent("ash_event", eventTile, expiration = now.plusSeconds(30))))
		}
		val service = service(api(listOf(kepo), listOf(ashEvent), resources = listOf(ashResource)), active)
		service.clock = Clock.fixed(now, ZoneOffset.UTC)

		assertNull(service.taskFor("Kepo"), "30 seconds left: no time to reach and work it")
	}

	@Test
	fun `an expired event is skipped`() = runTest {
		val expired = activeEvent("ash_event", eventTile, expiration = Instant.now().minusSeconds(60))
		val active = ActiveEventState().apply { replaceAll(listOf(expired)) }
		val service = service(api(listOf(kepo), listOf(ashEvent), resources = listOf(ashResource)), active)

		assertNull(service.taskFor("Kepo"))
	}

	@Test
	fun `a merchant event goes to the crafter, who sells the bank items no craft uses`() = runTest {
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("merchant_event", eventTile))) }
		val api = api(
			characters = listOf(renoir),
			events = listOf(merchantEvent),
			npcs = listOf(merchant),
			npcListings = listOf(
				NPCItem(code = "golden_egg", npc = "merchant", currency = "gold", buyPrice = 50, sellPrice = 10),
				NPCItem(code = "copper", npc = "merchant", currency = "gold", buyPrice = 2, sellPrice = 1),
			),
			craftMaterials = setOf("copper"),
			bank = mapOf("golden_egg" to 5, "copper" to 3),
			maps = listOf(bankTile, eventTile),
		)
		val service = service(
			api,
			active,
			world = FakeWorldGraph(
				WorldGraph(
					tiles = listOf(eventTile, bankTile),
					gridByMapId = mapOf(1 to 1, 271 to 1, 272 to 1),
				),
			),
		)

		assertNull(service.taskFor("Kepo"), "the merchant event is the crafter's")
		assertTrue(service.taskFor("Renoir") is WorldEventPriority.EventTask.Trade)

		assertTrue(service.step("Renoir"))

		assertEquals(
			"""{"code":"golden_egg","quantity":5}""",
			requests.single { it.first == "my/Renoir/action/npc/sell" }.second,
			"the unused item is sold; copper stays (a craft uses it)",
		)
	}

	@Test
	fun `a merchant event with nothing unused to sell is skipped`() = runTest {
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("merchant_event", eventTile))) }
		val api = api(
			characters = listOf(renoir),
			events = listOf(merchantEvent),
			npcs = listOf(merchant),
			npcListings = listOf(NPCItem(code = "copper", npc = "merchant", currency = "gold", sellPrice = 1)),
			craftMaterials = setOf("copper"),
			bank = mapOf("copper" to 3),
			maps = listOf(bankTile, eventTile),
		)

		assertNull(
			service(api, active).taskFor("Renoir"),
			"every item the merchant buys is used in a craft: the event must not starve the job",
		)
	}

	@Test
	fun `a merchant event never sells gear that cost a task material`() = runTest {
		// The owner's doctrine (2026-12): an item whose recipe chain needed a
		// task-only material is equipment for the crew — not sellable stock,
		// whatever a temporary merchant pays for it.
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("merchant_event", eventTile))) }
		val api = api(
			characters = listOf(renoir),
			events = listOf(merchantEvent),
			npcs = listOf(merchant),
			npcListings = listOf(NPCItem(code = "rare_ring", npc = "merchant", currency = "gold", sellPrice = 50)),
			bank = mapOf("rare_ring" to 1),
			maps = listOf(bankTile, eventTile),
			itemDetails = mapOf(
				"rare_ring" to Item(
					name = "Rare ring",
					code = "rare_ring",
					level = 1,
					type = "ring",
					subtype = "",
					description = "Cost a task material.",
					tradeable = true,
					craft = Craft(
						skill = CraftSkill.JEWELRYCRAFTING,
						level = 1,
						items = listOf(SimpleItem("magical_cure", 1)),
					),
				),
				"magical_cure" to Item(
					name = "Magical cure",
					code = "magical_cure",
					level = 1,
					type = "resource",
					subtype = "task",
					description = "A task reward.",
					tradeable = true,
				),
			),
		)

		assertNull(
			service(api, active).taskFor("Renoir"),
			"the only sellable stock is rare-cost gear: the event is skipped, the ring kept",
		)
		assertTrue(
			requests.none { it.first == "my/Renoir/action/bank/withdraw/item" },
			"the ring never leaves the bank",
		)
	}

	@Test
	fun `the step unclaims the interrupted chunk and clears the interrupt`() = runTest {
		val pool = WorkPool()
		val interrupts = InterruptFlag()
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("ash_event", eventTile))) }
		val service = service(api(listOf(kepo), listOf(ashEvent), resources = listOf(ashResource)), active, pool, interrupts)

		pool.queueWork(requester = "Renoir", itemCode = "ash_tree", quantity = 10)
		val chunk = pool.claim("Kepo")!!
		interrupts.request("Kepo", InterruptReason.MATERIAL_REQUEST)

		assertTrue(service.step("Kepo"), "the pass is spent on the event")

		val after = pool.queue().first { it.id == chunk.id }
		assertEquals(ChunkState.OPEN, after.state, "the chunk is unclaimed, its progress kept")
		assertNull(after.claimedBy)
		assertNull(interrupts.reasonOf("Kepo"), "the event pass is the interrupt's destination")

		// The event tile is unreachable in the empty test world: the event cools
		// down instead of starving the loop with a tight retry.
		assertTrue(!service.step("Kepo"))
	}

	// --- fixtures ---

	private fun service(
		api: GameApi,
		active: ActiveEventState,
		pool: WorkPool = WorkPool(),
		interrupts: InterruptFlag = InterruptFlag(),
		world: WorldGraphProvider = emptyWorld(),
	): WorldEventPriority {
		val movement = MovementService(api, world)
		val bank = BankService(api, PassthroughBankState(api))
		return WorldEventPriority(
			gameApi = api,
			movement = movement,
			production = ProductionService(
				movement, GatheringService(api), bank, BankErrand(movement, bank), CraftService(api), RecyclingService(api),
			),
			combat = CombatService(api, movement),
			gear = TaskGearService(api, movement, bank, EquipmentService(api)),
			pool = pool,
			interrupts = interrupts,
			activeEvents = active,
			trading = MerchantTradingService(
				api,
				movement,
				bank,
				MerchantService(api, movement, bank, BankErrand(movement, bank)),
				CraftPlanner(api, MaterialCostEstimator(api)),
			),
		)
	}

	@Suppress("LongParameterList")
	private fun api(
		characters: List<Character>,
		events: List<Event>,
		resources: List<Resource> = emptyList(),
		monsters: List<Monster> = emptyList(),
		npcs: List<NPC> = emptyList(),
		npcListings: List<NPCItem> = emptyList(),
		craftMaterials: Set<String> = emptySet(),
		bank: Map<String, Int> = emptyMap(),
		maps: List<GameMap> = emptyList(),
		itemDetails: Map<String, Item> = emptyMap(),
	): GameApi {
		requests.clear()
		val bankItems = bank.toMutableMap()
		val bag = mutableMapOf<String, Int>()
		var position = characters.first()
		var gold = 0
		fun snapshot(): Character = position.copy(
			gold = gold,
			inventory = bag.entries
				.filter { it.value > 0 }
				.mapIndexed { index, entry -> InventorySlot(slot = index, code = entry.key, quantity = entry.value) },
		)

		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path == "events" -> respond(page(Event.serializer(), events))

				path.startsWith("characters/") -> {
					val name = path.removePrefix("characters/")
					val character = if (name == position.name) snapshot() else characters.first { it.name == name }
					respond(envelope(Character.serializer(), character))
				}

				path.startsWith("resources/") -> {
					val code = path.removePrefix("resources/")
					respond(envelope(Resource.serializer(), resources.first { it.code == code }))
				}

				path.startsWith("monsters/") -> {
					val code = path.removePrefix("monsters/")
					respond(envelope(Monster.serializer(), monsters.first { it.code == code }))
				}

				path.startsWith("npcs/details/") -> {
					val code = path.removePrefix("npcs/details/")
					respond(envelope(NPC.serializer(), npcs.first { it.code == code }))
				}

				path.startsWith("npcs/items/") -> {
					val npc = path.removePrefix("npcs/items/")
					respond(page(NPCItem.serializer(), npcListings.filter { it.npc == npc }))
				}

				path == "items" -> {
					val material = request.url.parameters["craft_material"]
					val matching = if (material != null && material in craftMaterials) {
						listOf(
							Item(
								name = material, code = "${material}_product", level = 1, type = "resource",
								subtype = "", description = "Uses $material.", tradeable = true,
							),
						)
					} else {
						emptyList()
					}
					respond(page(Item.serializer(), matching))
				}

				path.startsWith("items/") -> {
					// The rare-cost check reads bank items by code; unknown codes
					// are plain un-crafted stock (never rare).
					val code = path.removePrefix("items/")
					val found = itemDetails[code] ?: Item(
						name = code,
						code = code,
						level = 1,
						type = "resource",
						subtype = "",
						description = "Unscripted item.",
						tradeable = true,
					)
					respond(envelope(Item.serializer(), found))
				}

				path == "my/bank/items" -> respond(
					page(SimpleItem.serializer(), bankItems.map { SimpleItem(it.key, it.value) }),
				)

				path == "maps" -> {
					val type = request.url.parameters["content_type"]
					val matching = maps.filter { type == null || it.skin == type }
					respond(page(GameMap.serializer(), matching))
				}

				path == "my/Renoir/action/move" -> {
					val move = json.decodeFromString(MoveRequest.serializer(), checkNotNull(body))
					val destination = maps.first { it.x == move.x && it.y == move.y }
					position = position.copy(x = destination.x, y = destination.y, mapId = destination.mapId)
					respond(
						envelope(
							MoveActionData.serializer(),
							MoveActionData(cooldown(), destination, path = emptyList(), character = snapshot()),
						),
					)
				}

				path == "my/Renoir/action/bank/withdraw/item" -> {
					json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body)).forEach {
						bankItems.merge(it.code, -it.quantity, Int::plus)
						bag.merge(it.code, it.quantity, Int::plus)
					}
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = snapshot()),
						),
					)
				}

				path == "my/Renoir/action/bank/deposit/item" -> {
					json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body)).forEach {
						bag.merge(it.code, -it.quantity, Int::plus)
						bankItems.merge(it.code, it.quantity, Int::plus)
					}
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = snapshot()),
						),
					)
				}

				path == "my/Renoir/action/npc/sell" -> {
					val sell = json.decodeFromString(NpcMerchantBuyRequest.serializer(), checkNotNull(body))
					val listing = npcListings.first { it.code == sell.code }
					val total = listing.sellPrice!! * sell.quantity
					bag.merge(sell.code, -sell.quantity, Int::plus)
					gold += total
					respond(
						envelope(
							NpcTransactionActionData.serializer(),
							NpcTransactionActionData(
								cooldown(),
								NpcItemTransaction(sell.code, sell.quantity, listing.currency, listing.sellPrice, total),
								snapshot(),
							),
						),
					)
				}

				path == "my/Renoir/action/bank/deposit/gold" -> {
					val quantity = json.decodeFromString(DepositWithdrawGoldRequest.serializer(), checkNotNull(body)).quantity
					gold -= quantity
					respond(
						envelope(
							BankGoldActionData.serializer(),
							BankGoldActionData(cooldown(), Gold(quantity), snapshot()),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	private fun eventDefinition(code: String, type: MapContentType, content: String) = Event(
		name = code,
		code = code,
		content = EventContent(type = type, code = content),
		maps = emptyList(),
		duration = 60,
		rate = 100,
	)

	private fun activeEvent(
		code: String,
		map: GameMap,
		expiration: Instant = Instant.now().plusSeconds(3600),
	) = ActiveEvent(
		name = code,
		code = code,
		map = map,
		previousMap = map,
		duration = 60,
		expiration = expiration.toString(),
		createdAt = Instant.now().toString(),
	)

	private fun tile(mapId: Int, x: Int = 4, y: Int = 5, skin: String = "event") = GameMap(
		mapId = mapId,
		name = "Event tile",
		skin = skin,
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-08T00:00:00Z",
		expiration = "2026-12-08T00:00:01Z",
	)

	private fun resource(code: String, skill: GatheringSkill, level: Int) = Resource(
		name = code,
		code = code,
		skill = skill,
		level = level,
		drops = listOf(DropRate(code = "ash_plank", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private fun monster() = Monster(
		name = "Chicken",
		code = "chicken",
		level = 1,
		type = MonsterType.NORMAL,
		hp = 10,
		attackFire = 1,
		attackEarth = 0,
		attackWater = 0,
		attackAir = 0,
		resFire = 0,
		resEarth = 0,
		resWater = 0,
		resAir = 0,
		criticalStrike = 0,
		initiative = 0,
		minGold = 1,
		maxGold = 2,
		drops = emptyList(),
	)

	private fun <T> page(serializer: KSerializer<T>, values: List<T>) = json.encodeToString(
		DataPage.serializer(serializer),
		DataPage(data = values, total = values.size, page = 1, size = 100, pages = 1),
	)

	private fun <T> envelope(serializer: KSerializer<T>, value: T) =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))
}
