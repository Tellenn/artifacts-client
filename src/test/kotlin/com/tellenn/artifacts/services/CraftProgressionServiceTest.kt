package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.CraftingRequest
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.RecyclingActionData
import com.tellenn.artifacts.api.model.action.RecyclingItems
import com.tellenn.artifacts.api.model.action.RecyclingRequest
import com.tellenn.artifacts.api.model.action.SkillActionData
import com.tellenn.artifacts.api.model.bank.Bank
import com.tellenn.artifacts.api.model.bank.BankExpansionActionData
import com.tellenn.artifacts.api.model.bank.BankExtension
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
import com.tellenn.artifacts.api.model.monster.Monster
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
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CraftProgressionServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val bankTile = tile(4, 5, 271, "Bank", "bank")
	private val workshopTile = tile(10, 0, 3, "Weaponcrafting workshop", "workshop")
	private val rocksTile = tile(6, 0, 6, "Copper rocks", "copper_rocks")
	private val merchantTile = tile(2, 2, 42, "Merchant", "merchant")

	/** Renoir: weapon and jewelry at 1, and a level-1 hand for every gathering skill when he must gather. */
	private val renoir = sampleCharacter(name = "Renoir")
		.copy(weaponcraftingLevel = 1, jewelrycraftingLevel = 1, gearcraftingLevel = 0, miningLevel = 1)

	private val copperSword = catalogItem("copper_sword", "weapon", Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("copper", 3))))
	private val copperRing = catalogItem("copper_ring", "ring", Craft(CraftSkill.JEWELRYCRAFTING, 1, listOf(SimpleItem("copper", 1))))

	/** The intermediate chain: ore → bar → sword. The bank holds ore, never the bar. */
	private val copperBar = catalogItem("copper_bar", "resource", Craft(CraftSkill.MINING, 1, listOf(SimpleItem("copper_ore", 10))))
	private val barSword = catalogItem("bar_sword", "weapon", Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("copper_bar", 1))))

	/**
	 * The wired pass and its acquisition ladder over one scripted transport.
	 * Destructures as (flow, pool, requests, sourcing): a three-way
	 * destructure simply ignores the ladder.
	 */
	private data class Scripted(
		val flow: CraftProgressionService,
		val pool: WorkPool,
		val requests: MutableList<Pair<String, String?>>,
		val sourcing: CraftSourcing,
	)

	/**
	 * A scripted [GameApi] with REAL state: the bank map and Renoir's bag
	 * both react to withdrawals, gatherings, crafts, merchant buys and
	 * deposits, so the grind loop drains the bank exactly like the game
	 * would. [resourceSkill] decides who can produce copper: a mining
	 * resource is Tellenn's to gather (delegated), anything else stays
	 * Renoir's own. [merchantListings] is the NPC catalog; [initialGold] the
	 * bank's gold.
	 */
	private fun script(
		initialBank: Map<String, Int>,
		resourceSkill: GatheringSkill = GatheringSkill.MINING,
		merchantListings: List<NPCItem> = emptyList(),
		initialGold: Int = 0,
		catalog: List<Item> = listOf(copperSword, copperRing),
		initialBag: Map<String, Int> = emptyMap(),
		refuseMoveTo: GameMap? = null,
		bankSlots: Int = 100,
		nextExpansionCost: Int = 0,
	): Scripted {
		val requests = mutableListOf<Pair<String, String?>>()
		val bank = initialBank.toMutableMap()
		val bag = initialBag.toMutableMap()
		var bankGold = initialGold
		var carriedGold = 0
		var slots = bankSlots
		var expansions = 0
		val recipes = catalog.filter { it.craft != null }.associate { it.code to it.craft!!.items }
		val copperRocks = Resource(
			name = "Copper rocks",
			code = "copper_rocks",
			skill = resourceSkill,
			level = 1,
			drops = listOf(DropRate(code = "copper", rate = 1, minQuantity = 1, maxQuantity = 1)),
		)

		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path == "items" -> {
					// The catalog scan filters by skill (the grind catalog) and by
					// material (the cooking policy checks who else uses an
					// ingredient); other filters are ignored.
					val material = request.url.parameters["craft_material"]
					val skill = request.url.parameters["craft_skill"]
					val matching = catalog.filter { item ->
						(material == null || item.craft?.items?.any { it.code == material } == true) &&
							(skill == null || item.craft?.skill?.wireName == skill)
					}
					respond(
						json.encodeToString(
							DataPage.serializer(Item.serializer()),
							DataPage(data = matching, total = matching.size, page = 1, size = 100, pages = 1),
						),
					)
				}

				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					// Unscripted materials (e.g. merchant-only ones) resolve as plain
					// non-craftable items, so the cost estimator treats them as unknown.
					val item = catalog.firstOrNull { it.code == code } ?: Item(
						name = code,
						code = code,
						level = 1,
						type = "resource",
						subtype = "",
						description = "Unscripted item.",
						tradeable = true,
					)
					respond(envelope(Item.serializer(), item))
				}

				path == "resources" -> {
					val drop = request.url.parameters["drop"]
					val matching = listOf(copperRocks).filter { resource ->
						drop == null || resource.drops.any { it.code == drop }
					}
					respond(
						json.encodeToString(
							DataPage.serializer(Resource.serializer()),
							DataPage(data = matching, total = matching.size, page = 1, size = 1, pages = 1),
						),
					)
				}

				path == "monsters" -> respond(
					json.encodeToString(
						DataPage.serializer(Monster.serializer()),
						DataPage(data = emptyList(), total = 0, page = 1, size = 1, pages = 1),
					),
				)

				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(
							data = bank.entries.map { SimpleItem(it.key, it.value) },
							total = bank.size,
							page = 1,
							size = 100,
							pages = 1,
						),
					),
				)

				path == "my/bank" -> respond(
					envelope(
						Bank.serializer(),
						Bank(slots = slots, expansions = expansions, nextExpansionCost = nextExpansionCost, gold = bankGold),
					),
				)

				path == "my/Renoir/action/bank/buy_expansion" -> {
					carriedGold -= nextExpansionCost
					slots += 20
					expansions += 1
					respond(
						envelope(
							BankExpansionActionData.serializer(),
							BankExpansionActionData(cooldown(), BankExtension(nextExpansionCost), renoirAt(bag, carriedGold)),
						),
					)
				}

				path == "npcs/items" -> {
					val code = request.url.parameters["code"]
					val matching = merchantListings.filter { code == null || it.code == code }
					respond(
						json.encodeToString(
							DataPage.serializer(NPCItem.serializer()),
							DataPage(data = matching, total = matching.size, page = 1, size = 100, pages = 1),
						),
					)
				}

				path == "maps" -> when {
					request.url.parameters["content_type"] == "bank" -> respond(page(bankTile))
					request.url.parameters["content_type"] == "workshop" -> respond(page(workshopTile))
					request.url.parameters["content_type"] == "npc" -> respond(page(merchantTile))
					request.url.parameters["content_code"] == "copper_rocks" -> respond(page(rocksTile))
					else -> error("unexpected maps query: ${request.url.parameters}")
				}

				path == "my/Renoir/action/move" -> {
					val target = json.decodeFromString(MoveProbe.serializer(), body!!)
					if (refuseMoveTo != null && target.x == refuseMoveTo.x && target.y == refuseMoveTo.y) {
						respond(
							"""{"error":{"code":496,"message":"Condition not met (tasks_farmer achievement_unlocked 1)"}}""",
							HttpStatusCode(496, "Condition not met"),
						)
					} else {
						respond(
							envelope(
								MoveActionData.serializer(),
								MoveActionData(cooldown(), destination = bankTile, path = emptyList(), character = renoirAt(bag, carriedGold)),
							),
						)
					}
				}

				path == "my/Renoir/action/gathering" -> {
					bag.merge("copper", 1, Int::plus)
					respond(
						envelope(
							SkillActionData.serializer(),
							SkillActionData(
								cooldown = cooldown(),
								details = SkillDetails(xp = 1, items = listOf(Drop("copper", 1))),
								character = renoirAt(bag, carriedGold),
							),
						),
					)
				}

				path == "my/Renoir/action/bank/withdraw/item" -> {
					json.decodeFromString(ListSerializer(SimpleItem.serializer()), body!!)
						.forEach { withdrawn ->
							bank.merge(withdrawn.code, -withdrawn.quantity, Int::plus)
							bag.merge(withdrawn.code, withdrawn.quantity, Int::plus)
						}
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = renoirAt(bag, carriedGold)),
						),
					)
				}

				path == "my/Renoir/action/bank/withdraw/gold" -> {
					val quantity = json.decodeFromString(DepositWithdrawGoldRequest.serializer(), body!!).quantity
					bankGold -= quantity
					carriedGold += quantity
					respond(
						envelope(
							BankGoldActionData.serializer(),
							BankGoldActionData(cooldown(), Gold(bankGold), renoirAt(bag, carriedGold)),
						),
					)
				}

				path == "my/Renoir/action/bank/deposit/gold" -> {
					val quantity = json.decodeFromString(DepositWithdrawGoldRequest.serializer(), body!!).quantity
					bankGold += quantity
					carriedGold -= quantity
					respond(
						envelope(
							BankGoldActionData.serializer(),
							BankGoldActionData(cooldown(), Gold(bankGold), renoirAt(bag, carriedGold)),
						),
					)
				}

				path == "my/Renoir/action/npc/buy" -> {
					val buy = json.decodeFromString(NpcMerchantBuyRequest.serializer(), body!!)
					val listing = merchantListings.first { it.code == buy.code }
					val unitPrice = listing.buyPrice!!
					val total = unitPrice * buy.quantity
					if (listing.currency == MerchantService.GOLD) {
						carriedGold -= total
					} else {
						bag.merge(listing.currency, -total, Int::plus)
					}
					bag.merge(buy.code, buy.quantity, Int::plus)
					respond(
						envelope(
							NpcTransactionActionData.serializer(),
							NpcTransactionActionData(
								cooldown = cooldown(),
								transaction = NpcItemTransaction(buy.code, buy.quantity, listing.currency, unitPrice, total),
								character = renoirAt(bag, carriedGold),
							),
						),
					)
				}

				path == "my/Renoir/action/crafting" -> {
					val crafted = json.decodeFromString(CraftingRequest.serializer(), body!!)
					recipes.getValue(crafted.code).forEach { material ->
						bag.merge(material.code, -material.quantity * crafted.quantity, Int::plus)
					}
					bag.merge(crafted.code, crafted.quantity, Int::plus)
					respond(
						envelope(
							SkillActionData.serializer(),
							SkillActionData(
								cooldown = cooldown(),
								details = SkillDetails(xp = 1, items = listOf(Drop(crafted.code, crafted.quantity))),
								character = renoirAt(bag, carriedGold),
							),
						),
					)
				}

				path == "my/Renoir/action/recycling" -> {
					val recycled = json.decodeFromString(RecyclingRequest.serializer(), body!!)
					bag.merge(recycled.code, -recycled.quantity, Int::plus)
					val materials = recipes.getValue(recycled.code)
					val units = materials.sumOf { it.quantity }
					val returned = if (recycled.enhanced) {
						RecyclingService.enhancedRecovery(units)
					} else {
						RecyclingService.normalRecovery(units)
					}
					// Deterministic stand-in for the game's random pick: cycle the recipe.
					val drops = (0 until returned).map { materials[it % materials.size].code }
					drops.forEach { bag.merge(it, 1, Int::plus) }
					val level = catalog.first { it.code == recycled.code }.level
					val gold = if (recycled.enhanced) {
						recycled.quantity * units * RecyclingService.goldPerIngredient(level)
					} else {
						0
					}
					carriedGold -= gold
					respond(
						envelope(
							RecyclingActionData.serializer(),
							RecyclingActionData(
								cooldown = cooldown(),
								details = RecyclingItems(
									items = drops.groupingBy { it }.eachCount().map { Drop(it.key, it.value) },
									enhanced = recycled.enhanced,
									gold = gold,
								),
								character = renoirAt(bag, carriedGold),
							),
						),
					)
				}

				path == "my/Renoir/action/bank/deposit/item" -> {
					json.decodeFromString(ListSerializer(SimpleItem.serializer()), body!!)
						.forEach { deposited ->
							bag.merge(deposited.code, -deposited.quantity, Int::plus)
							bank.merge(deposited.code, deposited.quantity, Int::plus)
						}
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = renoirAt(bag, carriedGold)),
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
		val pool = WorkPool()
		val costs = MaterialCostEstimator(gameApi)
		val sourcing = CraftSourcing(
			CraftService(gameApi),
			CraftPlanner(gameApi, costs),
			costs,
			movement,
			bankService,
			BankErrand(movement, bankService),
			GatheringService(gameApi),
			production,
			MerchantService(gameApi, movement, bankService, BankErrand(movement, bankService)),
			pool,
		)
		val flow = CraftProgressionService(
			gameApi,
			movement,
			bankService,
			BankErrand(movement, bankService),
			CraftService(gameApi),
			RecyclingService(gameApi),
			CraftPlanner(gameApi, costs),
			pool,
			sourcing,
		)
		return Scripted(flow, pool, requests, sourcing)
	}

	@Test
	fun `the pass crafts the crew gear first, then grinds and recycles the leveling crafts`() = runTest {
		val (flow, pool, requests) = script(initialBank = mapOf("copper" to 11))
		val crew = listOf(
			sampleCharacter(name = "Cloud").copy(ring1Slot = "copper_ring", ring2Slot = "copper_ring"),
			sampleCharacter(name = "Kepo").copy(level = 5),
		)

		val outcome = flow.work(renoir, crew)
		assertTrue(outcome.worked, "crafts happened this pass")

		val crafts = requests.filter { it.first == "my/Renoir/action/crafting" }
		assertEquals(
			13,
			crafts.size,
			"1 gear craft (two swords) + 2 sword cycles (the bank runs dry) + 10 ring cycles (the per-pass cap)",
		)

		// Gear first: the very first craft is the sword.
		assertEquals("""{"code":"copper_sword","quantity":2}""", crafts.first().second, "the gear craft precedes all grinding")
		val recycles = requests.filter { it.first == "my/Renoir/action/recycling" }
		assertEquals(12, recycles.size, "every leveling craft is recycled")
		assertEquals(
			10,
			recycles.count { it.second!!.contains("copper_ring") },
			"the ring returns its copper, so it feeds itself to the cap",
		)

		// The sword grind drains the bank first; its top-up is delegated (a
		// miner exists), never self-gathered.
		assertEquals(0, requests.count { it.first == "my/Renoir/action/gathering" }, "no self-gathering: the crew produces copper")
		assertEquals(1, pool.queue().size, "the sword top-up waits on the crew")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/bank/withdraw/gold" }, "no gold paid: the bank holds none, so plain stays the fallback")
	}

	@Test
	fun `the pass crafts at most five gear pieces, then grinds`() = runTest {
		val weapons = (1..5).map { n ->
			catalogItem("stock_sword_$n", "weapon", Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("copper", 1))))
		}
		val (flow, _, requests) = script(initialBank = mapOf("copper" to 100), catalog = weapons)

		flow.work(renoir, emptyList())

		val crafts = requests.filter { it.first == "my/Renoir/action/crafting" }
		assertEquals(15, crafts.size, "5 gear pieces (the per-pass cap) + 10 grind cycles")
		assertEquals(
			5,
			crafts.take(5).map { it.second }.distinct().size,
			"five different stock pieces, not the same one five times",
		)
	}

	@Test
	fun `task-material gear is crafted at most once per pass`() = runTest {
		val cure = Item(
			name = "Magical Cure",
			code = "magical_cure",
			level = 1,
			type = "resource",
			subtype = "task",
			description = "A task reward.",
			tradeable = true,
		)
		val plain = (1..2).map { n ->
			catalogItem("plain_sword_$n", "weapon", Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("copper", 1))))
		}
		val rare = (1..2).map { n ->
			catalogItem("rare_sword_$n", "weapon", Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("magical_cure", 1))))
		}
		val (flow, _, requests) = script(
			initialBank = mapOf("copper" to 100, "magical_cure" to 100),
			catalog = plain + rare + cure,
		)

		flow.work(renoir, emptyList())

		val gearCrafts = requests
			.map { it.first to it.second }
			.takeWhile { (path, _) -> path != "my/Renoir/action/recycling" }
			.filter { (path, _) -> path == "my/Renoir/action/crafting" }
			.map { (_, body) -> body }
		assertEquals(
			listOf(
				"""{"code":"plain_sword_1","quantity":2}""",
				"""{"code":"plain_sword_2","quantity":2}""",
				"""{"code":"rare_sword_1"}""",
			),
			gearCrafts.take(3),
			"the plain pieces go first (two of each), then the single task-material piece",
		)
		assertEquals(
			1,
			gearCrafts.count { it!!.contains("rare_sword") },
			"one task-material piece, never two: $gearCrafts",
		)
	}

	@Test
	fun `enhanced recycling is paid for whenever the bank can afford it`() = runTest {
		val bigRing = catalogItem("big_ring", "ring", Craft(CraftSkill.JEWELRYCRAFTING, 1, listOf(SimpleItem("copper", 6))))
		val (flow, pool, requests) = script(
			initialBank = mapOf("copper" to 6),
			initialGold = 100,
			catalog = listOf(bigRing),
		)
		val crew = listOf(sampleCharacter(name = "Cloud").copy(ring1Slot = "big_ring", ring2Slot = "big_ring"))

		flow.work(renoir, crew)

		val recycle = requests.single { it.first == "my/Renoir/action/recycling" }
		assertEquals("""{"code":"big_ring","enhanced":true}""", recycle.second, "6 units: enhanced returns 3, plain only 2")
		val goldWithdrawn = requests.single { it.first == "my/Renoir/action/bank/withdraw/gold" }
		assertEquals(
			30,
			json.decodeFromString(DepositWithdrawGoldRequest.serializer(), goldWithdrawn.second!!).quantity,
			"6 ingredients × 5 gold (item level 1)",
		)
		assertEquals(3, pool.queue().single().quantity, "3 copper came back, so only 3 are missing")
	}

	@Test
	fun `enhanced recycling stays unpaid when the bank is short on gold`() = runTest {
		val bigRing = catalogItem("big_ring", "ring", Craft(CraftSkill.JEWELRYCRAFTING, 1, listOf(SimpleItem("copper", 6))))
		val (flow, pool, requests) = script(
			initialBank = mapOf("copper" to 6),
			initialGold = 10,
			catalog = listOf(bigRing),
		)
		val crew = listOf(sampleCharacter(name = "Cloud").copy(ring1Slot = "big_ring", ring2Slot = "big_ring"))

		flow.work(renoir, crew)

		val recycle = requests.single { it.first == "my/Renoir/action/recycling" }
		assertEquals("""{"code":"big_ring"}""", recycle.second, "30 gold for enhanced, the bank has 10: recycle plain")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/bank/withdraw/gold" })
		assertEquals(4, pool.queue().single().quantity, "2 copper came back, so 4 are missing")
	}

	@Test
	fun `enhanced recycling is paid for even when the thirty percent rounds away`() = runTest {
		// The grind's ring: a one-unit recipe whose enhanced recycle returns
		// the same single copper as the plain one — the gold is paid anyway
		// (owner's call, 2026-12), pocketed at the bank before the craft.
		val (flow, pool, requests) = script(
			initialBank = mapOf("copper" to 1),
			initialGold = 100,
			catalog = listOf(copperRing),
		)
		val crew = listOf(sampleCharacter(name = "Cloud").copy(ring1Slot = "copper_ring", ring2Slot = "copper_ring"))

		flow.work(renoir, crew)

		val recycles = requests.filter { it.first == "my/Renoir/action/recycling" }
		assertEquals(10, recycles.size, "the recycled copper keeps the recipe fed to the per-pass cap")
		assertTrue(
			recycles.all { it.second == """{"code":"copper_ring","enhanced":true}""" },
			"every recycle is enhanced, even returning the same 1 copper",
		)
		val goldWithdrawn = requests.filter { it.first == "my/Renoir/action/bank/withdraw/gold" }
		assertEquals(10, goldWithdrawn.size, "one withdrawal per craft-and-recycle cycle")
		assertTrue(goldWithdrawn.all { it.second == """{"quantity":5}""" }, "1 ingredient × 5 gold (item level 1)")
		assertTrue(
			requests.indexOfFirst { it.first == "my/Renoir/action/bank/withdraw/gold" } <
				requests.indexOfFirst { it.first == "my/Renoir/action/crafting" },
			"the gold is pocketed before the craft it pays for",
		)
		assertEquals(emptyList(), pool.queue(), "nothing delegated: the ring recycles its own copper back")
	}

	@Test
	fun `a missing intermediate is refined from the bank before anyone gathers`() = runTest {
		val (flow, pool, requests) = script(
			initialBank = mapOf("copper_ore" to 30),
			catalog = listOf(copperBar, barSword),
		)
		val crew = listOf(sampleCharacter(name = "Cloud"))

		val outcome = flow.work(renoir, crew)

		assertTrue(outcome.worked)
		val crafts = requests.filter { it.first == "my/Renoir/action/crafting" }.map { it.second }
		val bar = crafts.indexOf("""{"code":"copper_bar"}""")
		val sword = crafts.indexOf("""{"code":"bar_sword"}""")
		assertTrue(bar >= 0, "the intermediate bar was crafted: $crafts")
		assertTrue(sword > bar, "the bar is refined before the sword that needs it: $crafts")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/gathering" }, "the bank holds the ore")
		assertTrue(pool.queue().none { it.itemCode == "copper_ore" }, "nothing was delegated for raw ore")
	}

	@Test
	fun `a shortfall the crew can cover is delegated in chunks, not self-gathered`() = runTest {
		val (flow, pool, requests) = script(initialBank = emptyMap())
		val crew = listOf(
			sampleCharacter(name = "Cloud").copy(ring1Slot = "copper_ring", ring2Slot = "copper_ring"),
		)

		flow.work(renoir, crew)

		assertEquals(0, requests.count { it.first == "my/Renoir/action/crafting" }, "nothing craftable — the materials are the crew's work now")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/bank/withdraw/item" })
		assertEquals(0, requests.count { it.first == "my/Renoir/action/gathering" }, "no self-gathering of delegated materials")

		val queued = pool.queue()
		assertTrue(queued.isNotEmpty(), "the shortfall is in the pool")
		assertTrue(queued.all { it.requester == "Renoir" && it.itemCode == "copper" }, "Renoir asked for copper")
		assertTrue(queued.all { it.goal != null }, "every need says what the copper is for, not just who asked")
		assertTrue(queued.any { it.goal == "copper_ring" }, "the grind's ring candidate is one of the goals")
		assertTrue(queued.all { it.state == ChunkState.OPEN }, "no gatherer has claimed them yet — the lock shows up when one does")
	}

	@Test
	fun `a cooking craft consumes banked ingredients and nothing else`() = runTest {
		val cooked = catalogItem("cooked_copper", "food", Craft(CraftSkill.COOKING, 1, listOf(SimpleItem("copper", 2))))
		val (_, pool, requests, sourcing) = script(initialBank = mapOf("copper" to 2), catalog = listOf(cooked))

		val after = sourcing.craft(renoir, "cooked_copper", 1)

		assertNotNull(after, "the cooking craft completed from the bank")
		assertEquals(emptyList(), pool.queue(), "cooking never asks the crew: the miner is not woken for it")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/gathering" }, "the cook never gathers")
		assertTrue(
			requests.any { it.first == "my/Renoir/action/crafting" && it.second == """{"code":"cooked_copper"}""" },
			"the banked copper fed the cooking craft",
		)
	}

	@Test
	fun `a cooking craft is skipped when the bank lacks an ingredient`() = runTest {
		val cooked = catalogItem("cooked_copper", "food", Craft(CraftSkill.COOKING, 1, listOf(SimpleItem("copper", 2))))
		val (_, pool, requests, sourcing) = script(initialBank = emptyMap(), catalog = listOf(cooked))

		val after = sourcing.craft(renoir, "cooked_copper", 1)

		assertNull(after, "no banked ingredient, no cook")
		assertEquals(emptyList(), pool.queue(), "nothing is queued to fill the gap either")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/gathering" }, "the cook does not acquire ingredients")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/crafting" }, "nothing was cooked")
	}

	@Test
	fun `a cooking recipe whose ingredient another trade needs is skipped`() = runTest {
		val cooked = catalogItem("cooked_copper", "food", Craft(CraftSkill.COOKING, 1, listOf(SimpleItem("copper", 2))))
		val potion = catalogItem("health_potion", "utility", Craft(CraftSkill.ALCHEMY, 1, listOf(SimpleItem("copper", 2))))
		val (_, pool, requests, sourcing) = script(initialBank = mapOf("copper" to 2), catalog = listOf(cooked, potion))

		val after = sourcing.craft(renoir, "cooked_copper", 1)

		assertNull(after, "the ingredient serves alchemy too: cooking ignores the recipe")
		assertEquals(emptyList(), pool.queue())
		assertEquals(0, requests.count { it.first == "my/Renoir/action/crafting" }, "nothing was cooked")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/gathering" })
	}

	@Test
	fun `an alchemy craft still delegates its materials to the crew`() = runTest {
		val potion = catalogItem("health_potion", "utility", Craft(CraftSkill.ALCHEMY, 1, listOf(SimpleItem("copper", 2))))
		val (_, pool, requests, sourcing) = script(initialBank = emptyMap(), catalog = listOf(potion))

		val after = sourcing.craft(renoir, "health_potion", 1)

		assertNull(after, "the brew waits for the delegated copper")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/gathering" }, "no self-gathering of delegated materials")
		val queued = pool.queue()
		assertTrue(queued.isNotEmpty(), "alchemy keeps using the crew")
		assertTrue(queued.all { it.itemCode == "copper" && it.goal == "health_potion" }, "the need names its goal")
	}

	@Test
	fun `a cooking chain stays in the bank for its intermediates too`() = runTest {
		val cookedBar = catalogItem("cooked_bar", "food", Craft(CraftSkill.COOKING, 1, listOf(SimpleItem("copper_bar", 1))))
		val barFromCopper = catalogItem("copper_bar", "resource", Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("copper", 2))))
		val (_, pool, requests, sourcing) = script(initialBank = emptyMap(), catalog = listOf(cookedBar, barFromCopper))

		val after = sourcing.craft(renoir, "cooked_bar", 1)

		assertNull(after, "the bank holds neither the bar nor the raw copper")
		assertEquals(emptyList(), pool.queue(), "the intermediate's shortfall is not delegated either")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/gathering" }, "the intermediate does not gather either")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/crafting" }, "nothing is refined without banked raw material")
	}

	@Test
	fun `a material nobody in the crew gathers stays the crafter's own to gather`() = runTest {
		// Fishing: no roster member gathers it, so the shortfall is NOT
		// delegated — Renoir keeps the self-gathering fallback.
		val (flow, pool, requests) = script(initialBank = emptyMap(), resourceSkill = GatheringSkill.FISHING)
		val crew = listOf(
			sampleCharacter(name = "Cloud").copy(ring1Slot = "copper_ring", ring2Slot = "copper_ring"),
		)

		flow.work(renoir, crew)

		assertEquals(9, requests.count { it.first == "my/Renoir/action/gathering" }, "6 copper for the two gear swords + 3 for the grind's sword top-up — all gathered by Renoir himself")
		val crafts = requests.filter { it.first == "my/Renoir/action/crafting" }
		assertEquals(2, crafts.size, "the gear swords from self-gathered copper, then one grind sword")
		assertEquals("""{"code":"copper_sword","quantity":2}""", crafts.first().second, "gear first, grind second")
		assertTrue(
			requests.indexOfFirst { it.first == "my/Renoir/action/gathering" } <
				requests.indexOfFirst { it.first == "my/Renoir/action/bank/withdraw/item" },
			"gathering precedes the withdrawal it feeds",
		)
		assertEquals(emptyList(), pool.queue(), "nothing delegated — the crew has no fisher")
	}

	@Test
	fun `a bag that fills while chasing a rare drop is banked and gathering resumes`() = runTest {
		// Fishing: no crew member gathers it, so Renoir gathers it himself.
		// His bag already holds 19 byproducts (capacity 20): it fills after one
		// more unit, long before the 3 copper the sword needs.
		val (flow, _, requests) = script(
			initialBank = emptyMap(),
			resourceSkill = GatheringSkill.FISHING,
			initialBag = mapOf("fish" to 19),
		)
		val crew = listOf(
			sampleCharacter(name = "Cloud").copy(ring1Slot = "copper_ring", ring2Slot = "copper_ring"),
		)
		val loaded = renoir.copy(
			inventory = listOf(InventorySlot(slot = 0, code = "fish", quantity = 19)),
		)

		val outcome = flow.work(loaded, crew)

		assertTrue(outcome.worked, "the demand completed: the bag was banked and gathering resumed")
		val crafts = requests.filter { it.first == "my/Renoir/action/crafting" }.map { it.second }
		assertTrue("""{"code":"copper_sword"}""" in crafts, "the sword was crafted from the gathered copper: $crafts")
		val firstDeposit = requests.indexOfFirst { it.first == "my/Renoir/action/bank/deposit/item" }
		val firstCraft = requests.indexOfFirst { it.first == "my/Renoir/action/crafting" }
		assertTrue(firstDeposit in 0 until firstCraft, "the byproducts were stashed before the craft")
		assertTrue(
			requests[firstDeposit].second!!.contains("fish"),
			"the stash holds the byproducts that filled the bag",
		)
	}

	@Test
	fun `a merchant-only material is bought for gold when the crew cannot produce it`() = runTest {
		val dustSword = catalogItem(
			"dust_sword",
			"weapon",
			Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("merchant_dust", 3))),
		)
		val (flow, _, requests) = script(
			initialBank = emptyMap(),
			merchantListings = listOf(
				NPCItem(code = "merchant_dust", npc = "merchant", currency = MerchantService.GOLD, buyPrice = 2),
			),
			initialGold = 12,
			catalog = listOf(dustSword),
		)
		val crew = listOf(sampleCharacter(name = "Cloud"))

		val outcome = flow.work(renoir, crew)

		assertTrue(outcome.worked, "the gear craft happened")
		assertEquals(
			listOf("""{"code":"merchant_dust","quantity":6}"""),
			requests.filter { it.first == "my/Renoir/action/npc/buy" }.map { it.second },
			"the merchant-only material was bought for both swords (once: the grind top-up is short on gold), not gathered",
		)
		assertEquals(0, requests.count { it.first == "my/Renoir/action/gathering" }, "nothing to gather")
		assertTrue(
			requests.any { it.first == "my/Renoir/action/crafting" && it.second == """{"code":"dust_sword","quantity":2}""" },
			"the bought material fed the craft",
		)
	}

	@Test
	fun `a craft whose merchant price the bank cannot pay is abandoned, not retried`() = runTest {
		val dustSword = catalogItem(
			"dust_sword",
			"weapon",
			Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("merchant_dust", 3))),
		)
		val (flow, _, requests) = script(
			initialBank = emptyMap(),
			merchantListings = listOf(
				NPCItem(code = "merchant_dust", npc = "merchant", currency = MerchantService.GOLD, buyPrice = 2),
			),
			initialGold = 0,
			catalog = listOf(dustSword),
		)

		val outcome = flow.work(renoir, listOf(sampleCharacter(name = "Cloud")))

		assertFalse(outcome.worked)
		assertEquals(
			1,
			requests.count { it.first == "npcs/items" },
			"the gear attempt abandons the material; the grind pass must not chase it again",
		)
	}

	@Test
	fun `a merchant-only material whose currency is gatherable is ground then bought`() = runTest {
		val dustSword = catalogItem(
			"dust_sword",
			"weapon",
			Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("merchant_dust", 3))),
		)
		val (flow, _, requests) = script(
			initialBank = emptyMap(),
			// No crew member gathers copper: Renoir grinds the merchant's currency himself.
			resourceSkill = GatheringSkill.FISHING,
			merchantListings = listOf(
				NPCItem(code = "merchant_dust", npc = "merchant", currency = "copper", buyPrice = 2),
			),
			catalog = listOf(dustSword),
		)
		val crew = listOf(sampleCharacter(name = "Cloud"))

		val outcome = flow.work(renoir, crew)

		assertTrue(outcome.worked)
		// 3 dust per sword × 2 copper each, ground twice: the two gear swords, then the grind top-up.
		assertEquals(18, requests.count { it.first == "my/Renoir/action/gathering" }, "the currency was ground")
		assertEquals(2, requests.count { it.first == "my/Renoir/action/npc/buy" }, "then each craft's dust was bought")
		assertEquals(
			"""{"code":"merchant_dust","quantity":6}""",
			requests.first { it.first == "my/Renoir/action/npc/buy" }.second,
		)
		assertTrue(
			requests.indexOfFirst { it.first == "my/Renoir/action/gathering" } <
				requests.indexOfFirst { it.first == "my/Renoir/action/npc/buy" },
			"grinding the prerequisite precedes the purchase it pays for",
		)
	}

	@Test
	fun `a task-coin trader is invisible - the rare craft waits for banked task materials`() = runTest {
		val cure = Item(
			name = "Magical Cure",
			code = "magical_cure",
			level = 1,
			type = "resource",
			subtype = "task",
			description = "A task reward.",
			tradeable = true,
		)
		val cureSword = catalogItem(
			"cure_sword",
			"weapon",
			Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("magical_cure", 1))),
		)
		// The live trap (pinned from /npcs/items?currency=tasks_coin): the
		// tasks trader sells the task material for task coins.
		val trader = NPCItem(code = "magical_cure", npc = "tasks_trader", currency = "tasks_coin", buyPrice = 8)
		val (flow, _, requests) = script(
			initialBank = mapOf("tasks_coin" to 50),
			merchantListings = listOf(trader),
			catalog = listOf(cureSword, cure),
		)

		val outcome = flow.work(renoir, listOf(sampleCharacter(name = "Cloud")))

		assertFalse(outcome.worked, "no craft: the material is unacquirable at a merchant")
		assertEquals(
			0,
			requests.count { it.first == "my/Renoir/action/npc/buy" },
			"task coins are never spent at a merchant, however affordable the listing looks",
		)
		assertEquals(
			0,
			requests.count { it.first == "my/Renoir/action/bank/withdraw/item" },
			"no coin (or anything else) leaves the bank for the unacquirable material",
		)

		// The doctrine's loop instead: a material banked by the exchanges
		// feeds the rare gear craft directly from the bank.
		val (supplied, _, suppliedRequests) = script(
			initialBank = mapOf("tasks_coin" to 10, "magical_cure" to 1),
			merchantListings = listOf(trader),
			catalog = listOf(cureSword, cure),
		)

		val suppliedOutcome = supplied.work(renoir, listOf(sampleCharacter(name = "Cloud")))

		assertTrue(suppliedOutcome.worked, "the banked task material feeds the craft")
		assertTrue(
			suppliedRequests.any { it.first == "my/Renoir/action/crafting" && it.second == """{"code":"cure_sword"}""" },
			"the rare piece was crafted from the banked cure",
		)
		assertEquals(0, suppliedRequests.count { it.first == "my/Renoir/action/npc/buy" }, "still no merchant")
	}

	@Test
	fun `a merchant tile the game refuses with 496 is skipped, not a failed pass`() = runTest {
		val dustSword = catalogItem(
			"dust_sword",
			"weapon",
			Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("merchant_dust", 3))),
		)
		val (flow, _, requests) = script(
			initialBank = emptyMap(),
			merchantListings = listOf(
				NPCItem(code = "merchant_dust", npc = "merchant", currency = MerchantService.GOLD, buyPrice = 2),
			),
			initialGold = 20,
			catalog = listOf(dustSword),
			refuseMoveTo = merchantTile,
		)

		val outcome = flow.work(renoir, listOf(sampleCharacter(name = "Cloud")))

		assertFalse(outcome.worked, "nothing could be crafted: the merchant is locked")
		val merchantMoves = requests
			.filter { it.first == "my/Renoir/action/move" }
			.map { json.decodeFromString(MoveProbe.serializer(), it.second!!) }
			.filter { it.x == merchantTile.x && it.y == merchantTile.y }
		assertEquals(1, merchantMoves.size, "the locked merchant is walked to once, then remembered: no retry")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/npc/buy" }, "no purchase at a locked merchant")
	}

	@Test
	fun `obsolete banked gear is recycled at the loop start, capped, and its materials banked`() = runTest {
		// A ring far below the crafter's level, with a recipe above his skill so
		// the rest of the pass (gear stock, grind) leaves it alone: only the
		// cleanup acts here.
		val oldRing = catalogItem(
			"old_ring",
			"ring",
			Craft(CraftSkill.JEWELRYCRAFTING, 20, listOf(SimpleItem("copper", 2))),
		).copy(level = 1)
		val (flow, _, requests) = script(initialBank = mapOf("old_ring" to 12), catalog = listOf(oldRing))
		val seasoned = renoir.copy(weaponcraftingLevel = 14, gearcraftingLevel = 14, jewelrycraftingLevel = 14)

		val outcome = flow.work(seasoned, emptyList())

		assertTrue(outcome.worked, "a recycle is work")
		assertEquals(
			listOf("""{"code":"old_ring","quantity":10}"""),
			requests.filter { it.first == "my/Renoir/action/recycling" }.map { it.second },
			"ten units per pass (the cap), not the twelve banked",
		)
		val withdrawn = json.decodeFromString(
			ListSerializer(SimpleItem.serializer()),
			requests.first { it.first == "my/Renoir/action/bank/withdraw/item" }.second!!,
		)
		assertEquals(listOf(SimpleItem("old_ring", 10)), withdrawn, "only the capped batch leaves the bank")
		val recycleIndex = requests.indexOfFirst { it.first == "my/Renoir/action/recycling" }
		val deposit = requests.drop(recycleIndex).first { it.first == "my/Renoir/action/bank/deposit/item" }
		assertTrue(deposit.second!!.contains("copper"), "the recovered material is banked: ${deposit.second}")
		assertEquals(
			0,
			requests.count { it.first == "my/Renoir/action/crafting" },
			"the recipe is above his skill: nothing to craft",
		)
	}

	@Test
	fun `the craft level is the lowest of the three skills, so a piece within ten levels is kept`() = runTest {
		val obsolete = catalogItem(
			"obsolete_ring",
			"ring",
			Craft(CraftSkill.JEWELRYCRAFTING, 20, listOf(SimpleItem("copper", 2))),
		).copy(level = 1)
		val boundary = catalogItem(
			"boundary_ring",
			"ring",
			Craft(CraftSkill.JEWELRYCRAFTING, 20, listOf(SimpleItem("copper", 2))),
		).copy(level = 4)
		val (flow, _, requests) = script(
			initialBank = mapOf("obsolete_ring" to 1, "boundary_ring" to 1),
			catalog = listOf(obsolete, boundary),
		)
		// The lowest skill (14) is the yardstick: level 4 is exactly ten below,
		// kept. The other two skills are far above, so a max (or a single other)
		// skill would recycle it too.
		val seasoned = renoir.copy(weaponcraftingLevel = 30, gearcraftingLevel = 30, jewelrycraftingLevel = 14)

		flow.work(seasoned, emptyList())

		assertEquals(
			listOf(RecyclingRequest(code = "obsolete_ring", quantity = 1)),
			requests.filter { it.first == "my/Renoir/action/recycling" }
				.map { json.decodeFromString(RecyclingRequest.serializer(), it.second!!) },
			"only the piece strictly more than ten levels below the craft level",
		)
	}

	@Test
	fun `obsolete gear that cost a task material is kept, plain obsolete gear is not`() = runTest {
		// The owner's doctrine (2026-12): an item that cost a rare element is
		// equipment for the crew - recycling it burns the task coins it cost.
		val cure = Item(
			name = "Magical Cure",
			code = "magical_cure",
			level = 1,
			type = "resource",
			subtype = "task",
			description = "A task reward.",
			tradeable = true,
		)
		val plainRing = catalogItem(
			"plain_ring",
			"ring",
			Craft(CraftSkill.JEWELRYCRAFTING, 20, listOf(SimpleItem("copper", 2))),
		).copy(level = 1)
		val rareRing = catalogItem(
			"rare_ring",
			"ring",
			Craft(CraftSkill.JEWELRYCRAFTING, 20, listOf(SimpleItem("magical_cure", 1))),
		).copy(level = 1)
		val (flow, _, requests) = script(
			initialBank = mapOf("plain_ring" to 2, "rare_ring" to 2),
			catalog = listOf(plainRing, rareRing, cure),
		)
		val seasoned = renoir.copy(weaponcraftingLevel = 14, gearcraftingLevel = 14, jewelrycraftingLevel = 14)

		val outcome = flow.work(seasoned, emptyList())

		assertTrue(outcome.worked, "the plain cleanup still runs")
		assertEquals(
			listOf("""{"code":"plain_ring","quantity":2}"""),
			requests.filter { it.first == "my/Renoir/action/recycling" }.map { it.second },
			"both rings are obsolete by level, but only the plain one is recycled",
		)
		assertTrue(
			requests.filter { it.first == "my/Renoir/action/bank/withdraw/item" }
				.none { it.second!!.contains("rare_ring") },
			"the rare-cost piece never leaves the bank",
		)
	}

	@Test
	fun `the grind never crafts and recycles a rare recipe, even one the bank can pay for`() = runTest {
		val cure = Item(
			name = "Magical Cure",
			code = "magical_cure",
			level = 1,
			type = "resource",
			subtype = "task",
			description = "A task reward.",
			tradeable = true,
		)
		// The rare ring would rank best: one banked material unit (a
		// withdrawal's cost) against the heavy sword's six.
		val rareRing = catalogItem(
			"rare_ring",
			"ring",
			Craft(CraftSkill.JEWELRYCRAFTING, 1, listOf(SimpleItem("magical_cure", 1))),
		)
		val heavySword = catalogItem(
			"heavy_sword",
			"weapon",
			Craft(CraftSkill.WEAPONCRAFTING, 1, listOf(SimpleItem("copper", 6))),
		)
		val (flow, _, requests) = script(
			initialBank = mapOf("magical_cure" to 50, "copper" to 100),
			catalog = listOf(rareRing, heavySword, cure),
		)

		val outcome = flow.work(renoir, emptyList())

		assertTrue(outcome.worked)
		val crafts = requests.filter { it.first == "my/Renoir/action/crafting" }.map { it.second }
		assertEquals(
			1,
			crafts.count { it!!.contains("rare_ring") },
			"one rare piece for the gear stock (kept), never a grind cycle: $crafts",
		)
		val recycles = requests.filter { it.first == "my/Renoir/action/recycling" }.map { it.second }
		assertTrue(recycles.none { it!!.contains("rare_ring") }, "the rare piece is never recycled")
		assertTrue(recycles.any { it!!.contains("heavy_sword") }, "the grind recycles the plain recipe only")
	}

	@Test
	fun `a nearly full bank is expanded with the bank's gold at the loop start`() = runTest {
		val (flow, _, requests) = script(
			initialBank = mapOf("copper" to 10),
			initialGold = 1000,
			bankSlots = 10,
			nextExpansionCost = 500,
		)

		flow.work(renoir, emptyList())

		val withdraw = requests.first { it.first == "my/Renoir/action/bank/withdraw/gold" }
		assertEquals("""{"quantity":500}""", withdraw.second, "the expansion price leaves the bank first")
		val buy = requests.indexOfFirst { it.first == "my/Renoir/action/bank/buy_expansion" }
		assertTrue(buy >= 0, "9 free slots (< 10) and 1000 gold: the expansion is bought")
		assertTrue(requests.indexOf(withdraw) < buy, "the gold is withdrawn before the purchase")
		assertTrue(
			buy < requests.indexOfFirst { it.first == "my/Renoir/action/crafting" },
			"the check runs when the loop starts, before any craft",
		)
	}

	@Test
	fun `a nearly full bank is left alone when the bank cannot pay the expansion`() = runTest {
		val (flow, _, requests) = script(
			initialBank = mapOf("copper" to 10),
			initialGold = 100,
			bankSlots = 10,
			nextExpansionCost = 500,
		)

		flow.work(renoir, emptyList())

		assertTrue(requests.any { it.first == "my/bank" }, "the bank was still checked")
		assertEquals(0, requests.count { it.first == "my/Renoir/action/bank/buy_expansion" }, "100 gold < 500: no purchase")
		assertEquals(
			0,
			requests.count {
				it.first == "my/Renoir/action/bank/withdraw/gold" && it.second == """{"quantity":500}"""
			},
			"no gold is withdrawn for an expansion the bank cannot pay",
		)
	}

	// --- fixtures ---

	/** Minimal mirror of the move request body, for asserting where the service sent the character. */
	@Serializable
	private data class MoveProbe(
		val x: Int,
		val y: Int,
		@SerialName("map_id") val mapId: Int? = null,
	)

	private fun renoirAt(bag: Map<String, Int>, gold: Int = 0): Character = renoir.copy(
		gold = gold,
		inventory = bag.entries
			.filter { it.value > 0 }
			.mapIndexed { index, entry -> InventorySlot(slot = index, code = entry.key, quantity = entry.value) },
	)

	private fun catalogItem(code: String, type: String, craft: Craft) = Item(
		name = code,
		code = code,
		level = 1,
		type = type,
		subtype = "",
		description = "A scripted item.",
		tradeable = true,
		craft = craft,
		recyclable = true,
	)

	private fun tile(x: Int, y: Int, mapId: Int, name: String, skin: String) = GameMap(
		mapId = mapId,
		name = name,
		skin = skin,
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun page(tile: GameMap) = json.encodeToString(
		DataPage.serializer(GameMap.serializer()),
		DataPage(data = listOf(tile), total = 1, page = 1, size = 100, pages = 1),
	)

	private inline fun <reified T> envelope(serializer: kotlinx.serialization.KSerializer<T>, value: T) =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-03T00:00:00Z",
		expiration = "2026-12-03T00:00:01Z",
	)
}
