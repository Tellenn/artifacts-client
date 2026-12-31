package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.model.action.DeleteItemActionData
import com.tellenn.artifacts.api.model.action.ItemActionRequest
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.MoveRequest
import com.tellenn.artifacts.api.model.action.SkillActionData
import com.tellenn.artifacts.api.model.action.UseItemActionData
import com.tellenn.artifacts.api.model.bank.BankGoldActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.bank.DepositWithdrawGoldRequest
import com.tellenn.artifacts.api.model.bank.Gold
import com.tellenn.artifacts.api.model.character.Character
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
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.npc.NpcItemTransaction
import com.tellenn.artifacts.api.model.npc.NpcMerchantBuyRequest
import com.tellenn.artifacts.api.model.npc.NpcTransactionActionData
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
import com.tellenn.artifacts.engine.ObjectiveKind
import com.tellenn.artifacts.engine.ObjectiveTracker
import com.tellenn.artifacts.command.GeAction
import com.tellenn.artifacts.command.ManualCommand
import com.tellenn.artifacts.command.ManualOrder
import com.tellenn.artifacts.command.ManualTaskState
import com.tellenn.artifacts.engine.GroupUpBoard
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.services.BankErrand
import com.tellenn.artifacts.services.BankItemActionService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CombatService
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.GatheringService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MaterialCrafter
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.RecyclingService
import com.tellenn.artifacts.services.RoamingCombatService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlin.time.Duration.Companion.seconds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManualTaskServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val bankTile = GameMap(
		mapId = 2, name = "Bank", skin = "bank_x", x = 5, y = 5,
		layer = MapLayer.OVERWORLD, access = MapAccess(type = MapAccessType.STANDARD),
	)

	private val merchantTile = GameMap(
		mapId = 3, name = "Merchant", skin = "merchant_x", x = 9, y = 9,
		layer = MapLayer.OVERWORLD, access = MapAccess(type = MapAccessType.STANDARD),
	)

	private val resourceTile = GameMap(
		mapId = 4, name = "Copper rocks", skin = "rocks_x", x = 3, y = 3,
		layer = MapLayer.OVERWORLD, access = MapAccess(type = MapAccessType.STANDARD),
		interactions = MapInteraction(content = MapContent(type = MapContentType.RESOURCE, code = "copper_rocks")),
	)

	private val allTiles = listOf(bankTile, merchantTile, resourceTile)

	private val copperRocks = Resource(
		name = "Copper rocks", code = "copper_rocks", skill = GatheringSkill.MINING, level = 1,
		drops = listOf(DropRate(code = "copper_ore", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private val chicken = Monster(
		name = "Chicken", code = "chicken", level = 1, type = MonsterType.NORMAL, hp = 10,
		attackFire = 0, attackEarth = 0, attackWater = 0, attackAir = 0,
		resFire = 0, resEarth = 0, resWater = 0, resAir = 0,
		criticalStrike = 0, initiative = 0, effects = emptyList(), minGold = 0, maxGold = 0,
		drops = listOf(DropRate(code = "chicken_wing", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private val listing = NPCItem(
		code = "merchant_dust", npc = "merchant", currency = "gold", buyPrice = 3, sellPrice = 1,
	)

	private val ironSword = Item(
		name = "Iron Sword", code = "iron_sword", level = 1, type = "weapon", subtype = "",
		description = "A sword.", tradeable = true,
		craft = Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1, items = listOf(SimpleItem("copper_ore", 1)), quantity = 1),
	)

	private val healthPotion = Item(
		name = "Health Potion", code = "health_potion", level = 1, type = "utility", subtype = "potion",
		description = "A potion.", tradeable = true,
		craft = Craft(skill = CraftSkill.ALCHEMY, level = 1, items = listOf(SimpleItem("copper_ore", 1)), quantity = 1),
	)

	private val itemCatalog = listOf(ironSword, healthPotion).associateBy { it.code }

	private fun <T> envelope(serializer: KSerializer<T>, value: T): String =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private fun <T> page(serializer: KSerializer<T>, data: List<T>): String =
		json.encodeToString(DataPage.serializer(serializer), DataPage(data, data.size, 1, 100, 1))

	private data class Script(
		val service: ManualTaskService,
		val requests: MutableList<Pair<String, String?>>,
		val interrupts: InterruptFlag,
		val pool: WorkPool,
		val bankStock: MutableMap<String, Int>,
		val objectives: ObjectiveTracker,
	)

	/**
	 * A scripted account: every character starts on map 1 empty-handed (Aerith
	 * carries 5 merchant dust), the world hosts one bank, merchant and copper
	 * rocks tile, and actions update the character and bank state so the next
	 * read sees their result. [materialCrafter] is what a craft order runs.
	 */
	private fun script(
		materialCrafter: MaterialCrafter = MaterialCrafter { character, _, _ -> character },
		bankStock: MutableMap<String, Int> = mutableMapOf(),
		pool: WorkPool = WorkPool(),
	): Script {
		val requests = mutableListOf<Pair<String, String?>>()
		val states = mutableMapOf<String, Character>()
		fun stateOf(name: String): Character = states.getOrPut(name) { sampleCharacter(name = name, x = 0, y = 0, mapId = 1) }
		states["Aerith"] = stateOf("Aerith").copy(
			inventory = listOf(InventorySlot(slot = 1, code = "merchant_dust", quantity = 5)),
		)

		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path.startsWith("characters/") ->
					respond(envelope(Character.serializer(), stateOf(path.removePrefix("characters/"))))

				path == "maps" -> {
					val data = when {
						request.url.parameters["content_type"] == "bank" -> listOf(bankTile)
						request.url.parameters["content_type"] == "npc" -> listOf(merchantTile)
						request.url.parameters["content_code"] == "copper_rocks" -> listOf(resourceTile)
						else -> error("unexpected maps filter: ${request.url.parameters}")
					}
					respond(page(GameMap.serializer(), data))
				}

				path == "resources" -> {
					val drop = request.url.parameters["drop"]
					val matching = listOf(copperRocks).filter { drop == null || it.drops.any { d -> d.code == drop } }
					respond(page(Resource.serializer(), matching))
				}

				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					respond(envelope(Item.serializer(), itemCatalog.getValue(code)))
				}

				path.startsWith("monsters/") -> {
					val code = path.removePrefix("monsters/")
					val target = listOf(chicken).firstOrNull { it.code == code } ?: error("unknown monster $code")
					respond(envelope(Monster.serializer(), target))
				}

				path == "my/bank/items" ->
					respond(page(SimpleItem.serializer(), bankStock.map { SimpleItem(it.key, it.value) }))

				path == "npcs/items/merchant" -> respond(page(NPCItem.serializer(), listOf(listing)))

				path.endsWith("/action/move") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/move")
					val probe = json.decodeFromString(MoveRequest.serializer(), checkNotNull(body))
					val destination = allTiles.first { it.x == probe.x && it.y == probe.y }
					val next = stateOf(name).copy(x = destination.x, y = destination.y, mapId = destination.mapId)
					states[name] = next
					respond(envelope(MoveActionData.serializer(), MoveActionData(cooldown(), destination, emptyList(), next)))
				}

				path.endsWith("/action/gathering") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/gathering")
					val current = stateOf(name)
					val carried = current.inventory.filter { it.isOccupied && it.code == "copper_ore" }.sumOf { it.quantity }
					val next = current.copy(inventory = listOf(InventorySlot(slot = 1, code = "copper_ore", quantity = carried + 1)))
					states[name] = next
					respond(
						envelope(
							SkillActionData.serializer(),
							SkillActionData(cooldown(), SkillDetails(xp = 1, items = listOf(Drop("copper_ore", 1))), next),
						),
					)
				}

				path.endsWith("/action/bank/deposit/item") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/bank/deposit/item")
					val items = json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body))
					items.forEach { bankStock.merge(it.code, it.quantity, Int::plus) }
					val next = stateOf(name).copy(inventory = emptyList())
					states[name] = next
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = next),
						),
					)
				}

				path.endsWith("/action/bank/withdraw/item") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/bank/withdraw/item")
					val items = json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body))
					items.forEach { bankStock.merge(it.code, -it.quantity, Int::plus) }
					val next = stateOf(name).copy(
						inventory = items.mapIndexed { index, item -> InventorySlot(slot = index, code = item.code, quantity = item.quantity) },
					)
					states[name] = next
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(cooldown(), items = items, bank = emptyList(), character = next),
						),
					)
				}

				path.endsWith("/action/bank/deposit/gold") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/bank/deposit/gold")
					val quantity = json.decodeFromString(DepositWithdrawGoldRequest.serializer(), checkNotNull(body)).quantity
					val next = stateOf(name).copy(gold = stateOf(name).gold - quantity)
					states[name] = next
					respond(envelope(BankGoldActionData.serializer(), BankGoldActionData(cooldown(), Gold(1000), next)))
				}

				path.endsWith("/action/delete") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/delete")
					val probe = json.decodeFromString(ItemActionRequest.serializer(), checkNotNull(body))
					val next = stateOf(name).copy(inventory = emptyList())
					states[name] = next
					respond(
						envelope(
							DeleteItemActionData.serializer(),
							DeleteItemActionData(cooldown(), SimpleItem(probe.code, probe.quantity), next),
						),
					)
				}

				path.endsWith("/action/use") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/use")
					val probe = json.decodeFromString(ItemActionRequest.serializer(), checkNotNull(body))
					val next = stateOf(name).copy(
						inventory = emptyList(),
						hp = (stateOf(name).hp + 25).coerceAtMost(stateOf(name).maxHp),
					)
					states[name] = next
					respond(
						envelope(
							UseItemActionData.serializer(),
							UseItemActionData(cooldown(), healthPotion.copy(code = probe.code), next),
						),
					)
				}

				path.endsWith("/action/npc/sell") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/npc/sell")
					val request = json.decodeFromString(NpcMerchantBuyRequest.serializer(), checkNotNull(body))
					val transaction = NpcItemTransaction(
						code = request.code,
						quantity = request.quantity,
						currency = listing.currency,
						price = checkNotNull(listing.sellPrice),
						totalPrice = checkNotNull(listing.sellPrice) * request.quantity,
					)
					val next = stateOf(name).copy(inventory = emptyList(), gold = stateOf(name).gold + transaction.totalPrice)
					states[name] = next
					respond(envelope(NpcTransactionActionData.serializer(), NpcTransactionActionData(cooldown(), transaction, next)))
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val world = emptyWorld()
		val movement = MovementService(gameApi, world)
		val bank = BankService(gameApi, PassthroughBankState(gameApi))
		val interrupts = InterruptFlag()
		val objectives = ObjectiveTracker()
		val taskGear = TaskGearService(gameApi, movement, bank, EquipmentService(gameApi))
		val service = ManualTaskService(
			gameApi = gameApi,
			fieldOrders = ManualFieldOrders(
				gameApi, movement, bank,
				ProductionService(movement, GatheringService(gameApi), bank, BankErrand(movement, bank), CraftService(gameApi), RecyclingService(gameApi)),
				materialCrafter,
				taskGear,
				RoamingCombatService(gameApi, movement, CombatService(gameApi, movement), bank, taskGear, world, BankErrand(movement, bank)),
				GroupUpService(gameApi, movement, taskGear, pool, GroupUpBoard(), interrupts),
				MaterialCostEstimator(gameApi),
				pool,
			),
			marketOrders = ManualMarketOrders(
				MerchantService(gameApi, movement, bank, BankErrand(movement, bank)),
				movement,
				bank,
				BankItemActionService(gameApi, bank, movement, BankErrand(movement, bank)),
			),
			exchangeOrders = ManualExchangeOrders(gameApi, movement, bank, BankErrand(movement, bank)),
			costs = MaterialCostEstimator(gameApi),
			pool = pool,
			interrupts = interrupts,
			objectives = objectives,
		)
		return Script(service, requests, interrupts, pool, bankStock, objectives)
	}

	@Test
	fun `orders route to the crew member owning the activity`() = runTest {
		val (service, _, _) = script()

		assertEquals("Tellenn", service.submit(ManualOrder.GATHER, ManualCommand(code = "copper_ore")).runner)
		assertEquals("Cloud", service.submit(ManualOrder.FIGHT, ManualCommand(monster = "chicken")).runner)
		assertEquals(
			"Cloud",
			service.submit(ManualOrder.GRIND, ManualCommand(monster = "chicken", code = "chicken_wing", quantity = 5)).runner,
		)
		assertEquals(
			"Aerith",
			service.submit(ManualOrder.MERCHANT_SELL, ManualCommand(npc = "merchant", code = "merchant_dust", quantity = 1)).runner,
		)
	}

	@Test
	fun `gathering an item no resource drops is refused at submission`() = runTest {
		val (service, _, _) = script()

		assertFailsWith<IllegalArgumentException> {
			service.submit(ManualOrder.GATHER, ManualCommand(code = "unknown_item"))
		}

		assertTrue(service.reports().isEmpty(), "a refused order is never queued")
	}

	@Test
	fun `an explicit character overrides the role routing`() = runTest {
		val (service, _, _) = script()

		val report = service.submit(ManualOrder.GATHER, ManualCommand(code = "copper_ore", character = "Kepo"))

		assertEquals("Kepo", report.runner, "the caller's character wins over the skill's gatherer")
	}

	@Test
	fun `an unknown character is refused at submission`() = runTest {
		val (service, _, _) = script()

		assertFailsWith<IllegalArgumentException> {
			service.submit(ManualOrder.FIGHT, ManualCommand(monster = "chicken", character = "Nobody"))
		}

		assertTrue(service.reports().isEmpty(), "a refused order is never queued")
	}

	@Test
	fun `only the routed runner drains an order`() = runTest {
		val (service, _, interrupts) = script()

		service.submit(ManualOrder.FIGHT, ManualCommand(monster = "chicken"))

		assertEquals(ManualTaskService.INTERRUPT_REASON, interrupts.reasonOf("Cloud"))
		assertNull(interrupts.reasonOf("Tellenn"), "only the runner is flagged")
		assertFalse(service.step("Kepo"))
		assertEquals(ManualTaskState.QUEUED, service.reports().single().state, "another character must not drain the order")
	}

	@Test
	fun `a gather order is run by the routed gatherer and banked`() = runTest {
		val (service, requests, interrupts) = script()
		service.submit(ManualOrder.GATHER, ManualCommand(code = "copper_ore", quantity = 1))

		assertTrue(service.step("Tellenn"))

		val report = service.reports().single()
		assertEquals(ManualTaskState.DONE, report.state)
		assertEquals("Tellenn", report.runner)
		assertEquals("gathered 1 ×\"copper_ore\" at \"copper_rocks\"", report.detail)
		assertNotNull(report.finishedAt)
		assertNull(interrupts.reasonOf("Tellenn"), "the step consumes the interrupt")
		assertTrue(requests.any { it.first == "my/Tellenn/action/gathering" }, "the gather action fired")
		assertTrue(requests.any { it.first == "my/Tellenn/action/bank/deposit/item" }, "the haul was banked")
	}

	@Test
	fun `a merchant sell order withdraws, sells and banks the proceeds`() = runTest {
		val (service, requests, _) = script()
		service.submit(ManualOrder.MERCHANT_SELL, ManualCommand(npc = "merchant", code = "merchant_dust", quantity = 3))

		assertTrue(service.step("Aerith"))

		val report = service.reports().single()
		assertEquals(ManualTaskState.DONE, report.state)
		assertEquals("3 ×\"merchant_dust\" sold to \"merchant\" for 3 gold", report.detail)
		val paths = requests.map { it.first }
		assertTrue(
			paths.indexOf("my/Aerith/action/bank/withdraw/item") < paths.indexOf("my/Aerith/action/npc/sell"),
			"the items must be carried before the sell",
		)
		assertTrue(paths.contains("my/Aerith/action/bank/deposit/gold"), "the proceeds are banked")
	}

	@Test
	fun `bank item orders route to the odd-job runner and honour the override`() = runTest {
		val (service, _, _) = script()

		assertEquals(
			"Aerith",
			service.submit(ManualOrder.BANK_USE, ManualCommand(code = "health_potion", quantity = 1)).runner,
		)
		assertEquals(
			"Kepo",
			service.submit(ManualOrder.BANK_DESTROY, ManualCommand(code = "iron_ore", quantity = 1, character = "Kepo")).runner,
			"the caller's character wins over the odd-job runner",
		)
	}

	@Test
	fun `a bank destroy order withdraws and destroys the ordered units`() = runTest {
		val (service, requests, _, _, bankStock) = script(bankStock = mutableMapOf("iron_ore" to 5))
		service.submit(ManualOrder.BANK_DESTROY, ManualCommand(code = "iron_ore", quantity = 2))

		assertTrue(service.step("Aerith"))

		val report = service.reports().single()
		assertEquals(ManualTaskState.DONE, report.state)
		assertEquals("destroyed 2 ×\"iron_ore\"", report.detail)
		assertEquals(3, bankStock["iron_ore"])
		val paths = requests.map { it.first }
		assertTrue(
			paths.indexOf("my/Aerith/action/bank/withdraw/item") < paths.indexOf("my/Aerith/action/delete"),
			"the units must be carried before the delete",
		)
	}

	@Test
	fun `a bank use order withdraws and uses the ordered units`() = runTest {
		val (service, _, _, _, bankStock) = script(bankStock = mutableMapOf("health_potion" to 2))
		service.submit(ManualOrder.BANK_USE, ManualCommand(code = "health_potion", quantity = 1))

		assertTrue(service.step("Aerith"))

		val report = service.reports().single()
		assertEquals(ManualTaskState.DONE, report.state)
		assertEquals("used 1 ×\"health_potion\"", report.detail)
		assertEquals(1, bankStock["health_potion"])
	}

	@Test
	fun `a queue serves a bank order only after the runner's pass and can cancel it`() = runTest {
		val (service, _, interrupts) = script(bankStock = mutableMapOf("iron_ore" to 5))
		val report = service.submit(ManualOrder.BANK_DESTROY, ManualCommand(code = "iron_ore", quantity = 1))

		assertEquals(ManualTaskState.QUEUED, service.report(report.id)!!.state, "it waits while the crew is busy")
		val cancelled = service.cancel(report.id)

		assertNotNull(cancelled)
		assertEquals(ManualTaskState.CANCELLED, cancelled.state)
		assertNull(interrupts.reasonOf("Aerith"), "the pointless interrupt is dropped")
		assertFalse(service.step("Aerith"), "the order is gone")
	}

	@Test
	fun `a bank order resubmitted with the same key runs once`() = runTest {
		val (service, _, _) = script(bankStock = mutableMapOf("iron_ore" to 5))
		val command = ManualCommand(code = "iron_ore", quantity = 2)

		val first = service.submit(ManualOrder.BANK_DESTROY, command, idempotencyKey = "bank-1")
		val replay = service.submit(ManualOrder.BANK_DESTROY, command, idempotencyKey = "bank-1")

		assertEquals(first.id, replay.id)
		assertEquals(1, service.reports().size, "the retry queued nothing")
	}

	@Test
	fun `one queue serves every order kind, oldest first`() = runTest {
		val (service, _, _) = script()
		service.submit(ManualOrder.MERCHANT_SELL, ManualCommand(npc = "merchant", code = "merchant_dust", quantity = 1))
		service.submit(ManualOrder.GRAND_EXCHANGE, ManualCommand(action = GeAction.CANCEL, orderId = "o1"))

		assertTrue(service.step("Aerith"))

		val reports = service.reports()
		assertEquals(ManualTaskState.DONE, reports.single { it.order == ManualOrder.MERCHANT_SELL }.state)
		assertEquals(
			ManualTaskState.QUEUED,
			reports.single { it.order == ManualOrder.GRAND_EXCHANGE }.state,
			"the newer order waits for the next pass",
		)
	}

	@Test
	fun `a wait returns the order as soon as it ends`() = runTest {
		val (service, _, _) = script()
		val report = service.submit(ManualOrder.GATHER, ManualCommand(code = "copper_ore", quantity = 1))

		// Real dispatcher on purpose: the wait polls with delays. On the
		// virtual-time test dispatcher the poll loop fast-forwards past its
		// 60s timeout whenever `step` is suspended on the HTTP engine's own
		// dispatcher, and the wait returns the stale RUNNING report.
		val waiting = async(Dispatchers.Default) { service.await(report.id) }
		assertTrue(service.step("Tellenn"))
		val finished = waiting.await()

		assertNotNull(finished)
		assertEquals(ManualTaskState.DONE, finished.state)
		assertEquals("gathered 1 ×\"copper_ore\" at \"copper_rocks\"", finished.detail)
	}

	@Test
	fun `a wait past its timeout returns the latest state`() = runTest {
		val (service, _, _) = script()
		val report = service.submit(ManualOrder.FIGHT, ManualCommand(monster = "chicken"))

		val latest = service.await(report.id, timeout = 1.seconds)

		assertEquals(ManualTaskState.QUEUED, latest?.state, "nothing ran: the timeout returns what there is")
	}

	@Test
	fun `an unknown order id has no report and no wait`() = runTest {
		val (service, _, _) = script()

		assertNull(service.report(99))
		assertNull(service.await(99))
	}

	@Test
	fun `a group-up order on a non-boss fails with the reason`() = runTest {
		val (service, _, _) = script()
		service.submit(ManualOrder.GROUP_UP, ManualCommand(monster = "chicken"))

		assertTrue(service.step("Cloud"))

		val report = service.reports().single()
		assertEquals(ManualTaskState.FAILED, report.state)
		assertTrue(report.detail!!.contains("not a boss"), report.detail)
	}

	@Test
	fun `a queued order can be cancelled and never runs`() = runTest {
		val (service, _, interrupts) = script()
		val report = service.submit(ManualOrder.FIGHT, ManualCommand(monster = "chicken"))

		val cancelled = service.cancel(report.id)

		assertNotNull(cancelled)
		assertEquals(ManualTaskState.CANCELLED, cancelled.state)
		assertNull(interrupts.reasonOf("Cloud"), "the pointless interrupt is dropped")
		assertFalse(service.step("Cloud"), "the order is gone")
	}

	@Test
	fun `an order that already ran cannot be cancelled`() = runTest {
		val (service, _, _) = script()
		val report = service.submit(ManualOrder.GRIND, ManualCommand(monster = "chicken", code = "wolf_fang", quantity = 1))
		assertTrue(service.step("Cloud"))

		assertNull(service.cancel(report.id))
		assertEquals(ManualTaskState.FAILED, service.report(report.id)!!.state)
	}

	@Test
	fun `a repeated idempotency key replays the original order instead of queuing twice`() = runTest {
		val (service, _, _) = script()
		val command = ManualCommand(code = "copper_ore", quantity = 1)

		val first = service.submit(ManualOrder.GATHER, command, idempotencyKey = "k1")
		val replay = service.submit(ManualOrder.GATHER, command, idempotencyKey = "k1")

		assertEquals(first.id, replay.id)
		assertEquals(1, service.reports().size, "the retry queued nothing")
	}

	@Test
	fun `reusing an idempotency key for a different order is refused`() = runTest {
		val (service, _, _) = script()
		service.submit(ManualOrder.GATHER, ManualCommand(code = "copper_ore"), idempotencyKey = "k1")

		assertFailsWith<IllegalArgumentException> {
			service.submit(ManualOrder.FIGHT, ManualCommand(monster = "chicken"), idempotencyKey = "k1")
		}
	}

	@Test
	fun `craft orders route by recipe skill`() = runTest {
		val (service, _, _) = script()

		assertEquals("Renoir", service.submit(ManualOrder.CRAFT, ManualCommand(code = "iron_sword")).runner)
		assertEquals("Aerith", service.submit(ManualOrder.CRAFT, ManualCommand(code = "health_potion")).runner)
	}

	@Test
	fun `a craft with banked materials is crafted and done`() = runTest {
		val stock = mutableMapOf<String, Int>()
		val (service, _, _, _, _) = script(
			materialCrafter = { character, code, _ -> stock.merge(code, 1, Int::plus); character },
			bankStock = stock,
		)
		val report = service.submit(ManualOrder.CRAFT, ManualCommand(code = "iron_sword"))

		assertTrue(service.step("Renoir"))

		val done = service.report(report.id)!!
		assertEquals(ManualTaskState.DONE, done.state)
		assertEquals("crafted 1 ×\"iron_sword\"", done.detail)
		assertNotNull(done.finishedAt)
	}

	@Test
	fun `a craft with missing materials waits, keeps the job running, and retries`() = runTest {
		val stock = mutableMapOf<String, Int>()
		val pool = WorkPool()
		var delegated = false
		val crafter = MaterialCrafter { character, code, _ ->
			if (!delegated) {
				pool.queueWork(character.name, "copper_ore", 3, goal = code)
				delegated = true
				null
			} else {
				stock.merge(code, 1, Int::plus)
				character
			}
		}
		val (service, _, _, _, _) = script(materialCrafter = crafter, bankStock = stock, pool = pool)
		val report = service.submit(ManualOrder.CRAFT, ManualCommand(code = "iron_sword"))

		assertFalse(service.step("Renoir"), "a waiting order does not claim the pass: the job still runs")
		val waiting = service.report(report.id)!!
		assertEquals(ManualTaskState.WAITING, waiting.state)
		assertTrue(waiting.detail!!.contains("waiting for materials: copper_ore"), waiting.detail)
		assertTrue(pool.queue().any { it.goal == "iron_sword" }, "the shortfall is on the crafting pool")

		assertTrue(service.step("Renoir"), "the retry crafts once the materials are there")
		assertEquals(ManualTaskState.DONE, service.report(report.id)!!.state)
	}

	@Test
	fun `cancelling a waiting craft releases its pool chunks`() = runTest {
		val pool = WorkPool()
		val (service, _, _, _, _) = script(
			materialCrafter = { character, code, _ ->
				pool.queueWork(character.name, "copper_ore", 3, goal = code)
				null
			},
			pool = pool,
		)
		val report = service.submit(ManualOrder.CRAFT, ManualCommand(code = "iron_sword"))
		assertFalse(service.step("Renoir"))

		val cancelled = service.cancel(report.id)

		assertNotNull(cancelled)
		assertEquals(ManualTaskState.CANCELLED, cancelled.state)
		assertTrue(pool.queue().none { it.goal == "iron_sword" }, "the crew stops working a cancelled goal")
	}

	@Test
	fun `a craft for an item already banked completes without crafting`() = runTest {
		val (service, _, _, _, _) = script(
			materialCrafter = { _, _, _ -> error("must not craft") },
			bankStock = mutableMapOf("iron_sword" to 1),
		)
		val report = service.submit(ManualOrder.CRAFT, ManualCommand(code = "iron_sword"))

		assertTrue(service.step("Renoir"))

		assertEquals(ManualTaskState.DONE, service.report(report.id)!!.state)
		assertTrue(service.report(report.id)!!.detail!!.contains("already in bank"))
	}

	@Test
	fun `a craft that cannot be acquired fails with the cause`() = runTest {
		val (service, _, _, _, _) = script(materialCrafter = { _, _, _ -> null })
		val report = service.submit(ManualOrder.CRAFT, ManualCommand(code = "iron_sword"))

		assertTrue(service.step("Renoir"))

		val failed = service.report(report.id)!!
		assertEquals(ManualTaskState.FAILED, failed.state)
		assertTrue(failed.detail!!.contains("cannot acquire"), failed.detail)
	}

	@Test
	fun `a failed order is reported and dropped, never retried`() = runTest {
		val (service, _, _) = script()
		service.submit(ManualOrder.GRIND, ManualCommand(monster = "chicken", code = "wolf_fang", quantity = 1))

		assertTrue(service.step("Cloud"), "the failing pass still runs (and ends) the order")

		val report = service.reports().single()
		assertEquals(ManualTaskState.FAILED, report.state)
		assertTrue(report.detail!!.contains("does not drop"), "the cause names the missing drop: ${report.detail}")
		assertNotNull(report.finishedAt)

		assertFalse(service.step("Cloud"), "no retry: the order is gone")
	}

	@Test
	fun `a failed order publishes its cause instead of leaving the character idle`() = runTest {
		val script = script()
		script.service.submit(
			ManualOrder.GRIND,
			ManualCommand(monster = "chicken", code = "wolf_fang", quantity = 1),
		)

		assertTrue(script.service.step("Cloud"))

		val error = script.objectives.resolve("Cloud")
		assertEquals(ObjectiveKind.ERROR, error?.kind)
		assertTrue(error!!.label.startsWith("Erreur : "), error.label)
		assertTrue(error.label.contains("does not drop"), "the cause is the order's failure: ${error.label}")
	}

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-09T00:00:00Z",
		expiration = "2026-12-09T00:00:01Z",
	)
}
