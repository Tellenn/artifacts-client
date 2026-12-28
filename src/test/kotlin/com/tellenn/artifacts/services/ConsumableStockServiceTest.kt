package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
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
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.Condition
import com.tellenn.artifacts.api.model.shared.ConditionOperator
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.support.FakeWorldGraph
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import com.tellenn.artifacts.world.WorldGraph
import com.tellenn.artifacts.world.WorldGraphProvider
import com.tellenn.artifacts.world.computeGrids
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals

class ConsumableStockServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val bankTile = GameMap(
		mapId = 271,
		name = "Bank",
		skin = "bank",
		x = 4,
		y = 5,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun item(code: String, effect: SimpleEffect, conditions: List<Condition> = emptyList()) = Item(
		name = code,
		code = code,
		level = 1,
		type = "consumable",
		subtype = "potion",
		description = "A consumable.",
		conditions = conditions,
		effects = listOf(effect),
		tradeable = true,
	)

	private fun recall() = item("recall_potion", SimpleEffect("teleport", 271, "Teleports to map ID 271."))
	private fun forestBank() = item("forest_bank_potion", SimpleEffect("teleport", 955, "Teleports to map ID 955."))
	private fun apple() = item("apple", SimpleEffect("heal", 50, "Restores 50 HP."))
	private fun chicken() = item("cooked_chicken", SimpleEffect("heal", 80, "Restores 80 HP."))

	/** The real payload shape: cooked porkchop is level-20 food (`level gt 19`). */
	private fun porkchop() = item(
		"cooked_porkchop",
		SimpleEffect("heal", 225, "Restores 225 HP."),
		listOf(Condition("level", ConditionOperator.GT, 19)),
	)


	private fun potion(
		code: String,
		kind: PotionKind,
		recipe: Craft? = Craft(CraftSkill.ALCHEMY, 1, listOf(SimpleItem("sunflower", 1)), 1),
	): Potion {
		val effect = when (kind) {
			PotionKind.HEALING -> SimpleEffect("restore", 100, "Restores 100 HP.")
			PotionKind.TELEPORT -> SimpleEffect("teleport", 271, "Teleports to map ID 271.")
			PotionKind.OTHER -> SimpleEffect("boost_hp", 10, "Boosts max HP.")
		}
		return Potion(
			Item(
				name = code,
				code = code,
				level = 1,
				type = if (kind == PotionKind.TELEPORT) "consumable" else "utility",
				subtype = "potion",
				description = "A potion.",
				effects = listOf(effect),
				craft = recipe,
				tradeable = true,
			),
			kind,
		)
	}

	/** A catalog over [potions] only (no teleport stock, no food). */
	private fun potionCatalog(vararg potions: Potion): ConsumableCatalog = object : ConsumableCatalog {
		override suspend fun teleportPotions(): Map<String, TeleportPotion> = emptyMap()

		override suspend fun food(): Map<String, Food> = emptyMap()

		override suspend fun potions(): Map<String, Potion> = potions.associateBy { it.item.code }
	}

	/** A gatherable resource fixture: [code]'s tiles drop [drops] at [level] of [skill]. */
	private fun resource(code: String, skill: GatheringSkill, level: Int, drops: List<String>) = Resource(
		name = code,
		code = code,
		skill = skill,
		level = level,
		drops = drops.map { DropRate(code = it, rate = 1, minQuantity = 1, maxQuantity = 1) },
	)

	/** A raw material catalog entry, craftable through [craft] (null = not craftable). */
	private fun material(code: String, craft: Craft? = null) = Item(
		name = code,
		code = code,
		level = 1,
		type = "resource",
		subtype = "material",
		description = "A material.",
		tradeable = true,
		craft = craft,
	)

	/** A monster that drops [code] — what the fighter's combat-chunk lane serves. */
	private fun monsterDropping(code: String) = Monster(
		name = code,
		code = "monster_of_$code",
		level = 1,
		type = MonsterType.NORMAL,
		hp = 10,
		attackFire = 0, attackEarth = 0, attackWater = 0, attackAir = 0,
		resFire = 0, resEarth = 0, resWater = 0, resAir = 0,
		criticalStrike = 0, initiative = 0,
		minGold = 0, maxGold = 0,
		drops = listOf(DropRate(code = code, rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	/** A world tile hosting the resource [code] — what the gate's in-memory scan looks for. */
	private fun resourceTile(mapId: Int, code: String) = GameMap(
		mapId = mapId,
		name = code,
		skin = "resource",
		x = 10,
		y = 10,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
		interactions = MapInteraction(content = MapContent(MapContentType.RESOURCE, code)),
	)

	/** The production antidote shape: alchemy 30, two bars, a sap and a leaf per craft. */
	private fun antidote() = potion(
		"antidote",
		PotionKind.OTHER,
		recipe = Craft(
			CraftSkill.ALCHEMY, 30,
			listOf(SimpleItem("strangold_bar", 2), SimpleItem("maple_sap", 1), SimpleItem("glowstem_leaf", 1)),
			2,
		),
	)

	/** An in-memory catalog over [items]: teleport effects become travel stock, heal effects food. */
	private fun catalog(vararg items: Item): ConsumableCatalog = object : ConsumableCatalog {
		override suspend fun teleportPotions(): Map<String, TeleportPotion> =
			items.mapNotNull { item ->
				val destination = item.effects.firstOrNull { it.code == "teleport" }?.value ?: return@mapNotNull null
				item.code to TeleportPotion(item, destination)
			}.toMap()

		override suspend fun food(): Map<String, Food> =
			items.mapNotNull { item ->
				val heal = item.effects.firstOrNull { it.code == "heal" }?.value ?: return@mapNotNull null
				item.code to Food(item, heal)
			}.toMap()
	}

	private fun inventory(vararg stacks: Pair<String, Int>): List<InventorySlot> =
		stacks.mapIndexed { index, (code, quantity) -> InventorySlot(slot = index, code = code, quantity = quantity) }

	private fun Character.holding(): Map<String, Int> =
		inventory.filter { it.isOccupied }
			.groupBy({ it.code }, { it.quantity })
			.mapValues { (_, quantities) -> quantities.sum() }

	private fun Character.withHolding(held: Map<String, Int>): Character = copy(
		inventory = held.entries.filter { it.value > 0 }
			.mapIndexed { index, (code, quantity) -> InventorySlot(slot = index, code = code, quantity = quantity) },
	)

	/**
	 * A [ConsumableStockService] over a scripted transport: the account bank is
	 * [startBank] (kept in sync by deposit/withdraw), a move parks the
	 * character on [bankTile], the servability gate's catalog reads answer
	 * from [resources] (the resource dropping each material), [items] (the
	 * materials' own recipes) and [monsterDrops] (what some monster drops),
	 * and the gate's world scan reads [world]. Captures each request's path
	 * and body. [Scripted.bank] is the engine's live bank, so a test can
	 * steer the stock between calls.
	 */
	private fun script(
		character: Character,
		startBank: Map<String, Int>,
		catalog: ConsumableCatalog,
		resources: Map<String, Resource> = emptyMap(),
		items: Map<String, Item> = emptyMap(),
		monsterDrops: Set<String> = emptySet(),
		world: WorldGraphProvider = emptyWorld(),
	): Scripted {
		val requests = mutableListOf<Pair<String, String?>>()
		var state = character
		val bank = startBank.toMutableMap()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(bank.map { SimpleItem(it.key, it.value) }, bank.size, 1, 100, 1),
					),
				)

				path == "my/characters" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(ListSerializer(Character.serializer())),
						GameEnvelope(listOf(character)),
					),
				)

				// The servability gate: the resource dropping each material.
				path == "resources" -> {
					val drop = request.url.parameters["drop"]
					val data = listOfNotNull(resources[drop])
					respond(
						json.encodeToString(
							DataPage.serializer(Resource.serializer()),
							DataPage(data, data.size, 1, 1, 1),
						),
					)
				}

				// The servability gate: a material's own craft recipe.
				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Item.serializer()),
							GameEnvelope(items[code] ?: error("unexpected item lookup: $code")),
						),
					)
				}

				// The servability gate: what some monster drops.
				path == "monsters" -> {
					val drop = request.url.parameters["drop"]
					val data = if (drop != null && drop in monsterDrops) listOf(monsterDropping(drop)) else emptyList()
					respond(
						json.encodeToString(
							DataPage.serializer(Monster.serializer()),
							DataPage(data, data.size, 1, 1, 1),
						),
					)
				}

				path == "maps" -> respond(
					json.encodeToString(
						DataPage.serializer(GameMap.serializer()),
						DataPage(listOf(bankTile), 1, 1, 100, 1),
					),
				)

				path == "my/${character.name}/action/move" -> {
					state = state.copy(x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId, layer = bankTile.layer)
					respond(envelope(MoveActionData.serializer(), MoveActionData(cooldown(), bankTile, emptyList(), state)))
				}

				path == "my/${character.name}/action/bank/deposit/item" -> {
					val items = json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body))
					items.forEach { bank.merge(it.code, it.quantity, Int::plus) }
					val held = state.holding().toMutableMap()
					items.forEach { held.merge(it.code, -it.quantity, Int::plus) }
					state = state.withHolding(held)
					respond(envelope(BankItemActionData.serializer(), BankItemActionData(cooldown(), items, bank.map { SimpleItem(it.key, it.value) }, state)))
				}

				path == "my/${character.name}/action/bank/withdraw/item" -> {
					val items = json.decodeFromString(ListSerializer(SimpleItem.serializer()), checkNotNull(body))
					items.forEach { bank.merge(it.code, -it.quantity, Int::plus) }
					val held = state.holding().toMutableMap()
					items.forEach { held.merge(it.code, it.quantity, Int::plus) }
					state = state.withHolding(held)
					respond(envelope(BankItemActionData.serializer(), BankItemActionData(cooldown(), items, bank.map { SimpleItem(it.key, it.value) }, state)))
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val service = ConsumableStockService(
			BankService(gameApi, PassthroughBankState(gameApi), catalog),
			MovementService(gameApi, world),
			catalog,
			MaterialCostEstimator(gameApi),
			world,
			CraftService(gameApi),
		)
		return Scripted(service, requests, bank)
	}

	/** What a scripted service exposes to its test: the flow's captured requests and the live bank. */
	private data class Scripted(
		val service: ConsumableStockService,
		val requests: MutableList<Pair<String, String?>>,
		val bank: MutableMap<String, Int>,
	)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-03T00:00:00Z",
		expiration = "2026-12-03T00:00:01Z",
	)

	private inline fun <reified T> envelope(serializer: kotlinx.serialization.KSerializer<T>, value: T) =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private fun List<Pair<String, String?>>.bodyOf(path: String): List<SimpleItem> =
		json.decodeFromString(
			ListSerializer(SimpleItem.serializer()),
			checkNotNull(single { it.first == path }.second),
		)

	@Test
	fun `banking keeps the teleport potions and tops every kind back to two`() = runTest {
		val character = sampleCharacter(
			name = "Cloud", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId,
			inventory = inventory("recall_potion" to 1, "copper" to 5),
		)
		val (service, requests) = script(
			character,
			startBank = mapOf("recall_potion" to 10, "forest_bank_potion" to 3),
			catalog = catalog(recall(), forestBank()),
		)

		val after = service.bankAndRestockTeleports(character)

		assertEquals(
			listOf(SimpleItem("copper", 5)),
			requests.bodyOf("my/Cloud/action/bank/deposit/item"),
			"the carried recall potion is not deposited",
		)
		assertEquals(
			listOf(SimpleItem("recall_potion", 1), SimpleItem("forest_bank_potion", 2)),
			requests.bodyOf("my/Cloud/action/bank/withdraw/item"),
			"each kind is topped back to two",
		)
		assertEquals(mapOf("recall_potion" to 2, "forest_bank_potion" to 2), after.holding())
	}

	@Test
	fun `the surplus beyond two of a teleport kind is banked, two stay for travel`() = runTest {
		val character = sampleCharacter(
			name = "Cloud", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId,
			inventory = inventory("recall_potion" to 4),
		)
		val (service, requests) = script(character, startBank = mapOf("recall_potion" to 10), catalog = catalog(recall()))

		val after = service.bankAndRestockTeleports(character)

		assertEquals(2, after.holding().getValue("recall_potion"), "two potions stay for travel")
		assertEquals(
			listOf(SimpleItem("recall_potion", 2)),
			requests.bodyOf("my/Cloud/action/bank/deposit/item"),
			"the surplus feeds the shared bank reserve",
		)
		assertEquals(emptyList(), requests.filter { it.first.endsWith("withdraw/item") })
	}

	@Test
	fun `any bank visit tops the travel stock up, not only the task-completion path`() = runTest {
		val character = sampleCharacter(
			name = "Cloud", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId,
			inventory = inventory("copper" to 5),
		)
		val (service, _) = script(
			character,
			startBank = mapOf("recall_potion" to 10, "apple" to 5),
			catalog = catalog(recall(), apple()),
		)

		val after = service.provisionFood(character)

		assertEquals(2, after.holding().getValue("recall_potion"), "a food withdrawal restocks the travel stock too")
	}

	@Test
	fun `a fighter carrying no food takes the best food from the bank`() = runTest {
		val character = sampleCharacter(name = "Cloud", x = 0, y = 0, mapId = 1)
		val (service, requests) = script(
			character,
			startBank = mapOf("apple" to 5, "cooked_chicken" to 25),
			catalog = catalog(apple(), chicken()),
		)

		val after = service.provisionFood(character)

		assertEquals(
			listOf("my/bank/items", "maps", "my/Cloud/action/move", "my/Cloud/action/bank/withdraw/item"),
			requests.map { it.first },
			"the bank has food, so the character walks to it and withdraws",
		)
		assertEquals(
			listOf(SimpleItem("cooked_chicken", ConsumableStockService.FOOD_TARGET)),
			requests.bodyOf("my/Cloud/action/bank/withdraw/item"),
			"the highest-heal food is taken, capped at the target",
		)
		assertEquals(mapOf("cooked_chicken" to ConsumableStockService.FOOD_TARGET), after.holding())
	}

	@Test
	fun `no bank food means no bank trip`() = runTest {
		val character = sampleCharacter(name = "Cloud", x = 0, y = 0, mapId = 1)
		val (service, requests) = script(character, startBank = mapOf("copper" to 5), catalog = catalog(chicken()))

		val after = service.provisionFood(character)

		assertEquals(character, after)
		assertEquals(listOf("my/bank/items"), requests.map { it.first }, "one free bank read, no travel")
	}

	@Test
	fun `a fighter already carrying food takes none`() = runTest {
		val character = sampleCharacter(
			name = "Cloud", x = 0, y = 0, mapId = 1,
			inventory = inventory("apple" to 1),
		)
		val (service, requests) = script(character, startBank = mapOf("cooked_chicken" to 5), catalog = catalog(apple(), chicken()))

		val after = service.provisionFood(character)

		assertEquals(character, after)
		assertEquals(emptyList(), requests, "carried food is enough — no bank read, no travel")
	}

	@Test
	fun `food above the fighter's level is never withdrawn`() = runTest {
		val character = sampleCharacter(name = "Renoir", x = 0, y = 0, mapId = 1)
		val (service, requests) = script(
			character,
			startBank = mapOf("cooked_porkchop" to 10),
			catalog = catalog(porkchop()),
		)

		val after = service.provisionFood(character)

		assertEquals(character, after)
		assertEquals(
			listOf("my/bank/items"),
			requests.map { it.first },
			"one free bank read, no travel for a food the fighter cannot use",
		)
	}

	@Test
	fun `the best food the fighter can use wins over a stronger one it cannot`() = runTest {
		val character = sampleCharacter(name = "Renoir", x = 0, y = 0, mapId = 1)
		val (service, requests) = script(
			character,
			startBank = mapOf("cooked_porkchop" to 10, "apple" to 50),
			catalog = catalog(porkchop(), apple()),
		)

		val after = service.provisionFood(character)

		assertEquals(
			listOf(SimpleItem("apple", ConsumableStockService.FOOD_TARGET)),
			requests.bodyOf("my/Renoir/action/bank/withdraw/item"),
			"the 225-HP porkchop is skipped: its level condition is not met",
		)
		assertEquals(mapOf("apple" to ConsumableStockService.FOOD_TARGET), after.holding())
	}

	@Test
	fun `carrying only food it cannot use, the fighter still takes usable food`() = runTest {
		val character = sampleCharacter(
			name = "Renoir", x = 0, y = 0, mapId = 1,
			inventory = inventory("cooked_porkchop" to 2),
		)
		val (service, requests) = script(
			character,
			startBank = mapOf("apple" to 50),
			catalog = catalog(porkchop(), apple()),
		)

		val after = service.provisionFood(character)

		assertEquals(
			listOf(SimpleItem("apple", ConsumableStockService.FOOD_TARGET)),
			requests.bodyOf("my/Renoir/action/bank/withdraw/item"),
			"unusable carried food does not count as fight stock",
		)
		assertEquals(
			mapOf("cooked_porkchop" to 2, "apple" to ConsumableStockService.FOOD_TARGET),
			after.holding(),
		)
	}

	@Test
	fun `a potion under half its target is brewed up to the batch`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val healing = potion("health_potion", PotionKind.HEALING)
		val (service, _) = script(
			character,
			startBank = mapOf("health_potion" to 10, "sunflower" to 500),
			catalog = potionCatalog(healing),
		)
		val brews = mutableListOf<Triple<String, String, Int>>()

		val attempt = service.restockPotions(character, listOf(character)) { current, code, quantity ->
			brews += Triple(current.name, code, quantity)
			current
		}

		assertEquals("health_potion", attempt?.code)
		assertEquals(20, attempt?.quantity, "the pass batch caps the 390 missing")
		assertEquals(true, attempt?.brewed)
		assertEquals(listOf(Triple("Aerith", "health_potion", 20)), brews)
	}

	@Test
	fun `a potion at half its target or more is left alone`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val healing = potion("health_potion", PotionKind.HEALING)
		val (service, _) = script(
			character,
			startBank = mapOf("health_potion" to 200, "sunflower" to 500),
			catalog = potionCatalog(healing),
		)

		val attempt = service.restockPotions(character, listOf(character)) { _, _, _ -> error("nothing should brew at half") }

		assertEquals(null, attempt)
	}

	@Test
	fun `the most depleted potion kind is brewed first`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val healing = potion("health_potion", PotionKind.HEALING)
		val recall = potion("recall_potion", PotionKind.TELEPORT)
		val (service, _) = script(
			character,
			// 99/200 = 49.5% is more depleted than 199/400 = 49.75%
			startBank = mapOf("health_potion" to 199, "recall_potion" to 99, "sunflower" to 500),
			catalog = potionCatalog(healing, recall),
		)
		val brewed = mutableListOf<String>()

		service.restockPotions(character, listOf(character)) { current, code, _ ->
			brewed += code
			current
		}

		assertEquals(listOf("recall_potion"), brewed)
	}

	@Test
	fun `an uncraftable potion is skipped`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val elixir = potion("diabolic_elixir", PotionKind.OTHER, recipe = null)
		val healing = potion("health_potion", PotionKind.HEALING)
		val (service, _) = script(
			character,
			startBank = mapOf("sunflower" to 500),
			catalog = potionCatalog(elixir, healing),
		)
		val brewed = mutableListOf<String>()

		service.restockPotions(character, listOf(character)) { current, code, _ ->
			brewed += code
			current
		}

		assertEquals(listOf("health_potion"), brewed, "the recipe-less elixir is never a target")
	}

	@Test
	fun `a potion above her level is skipped`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val tooHigh = potion(
			"enhanced_health_potion",
			PotionKind.HEALING,
			recipe = Craft(CraftSkill.ALCHEMY, 50, listOf(SimpleItem("sunflower", 1)), 1),
		)
		val brewable = potion("small_health_potion", PotionKind.HEALING)
		val (service, _) = script(
			character,
			startBank = mapOf("sunflower" to 500),
			catalog = potionCatalog(tooHigh, brewable),
		)
		val brewed = mutableListOf<String>()

		service.restockPotions(character, listOf(character)) { current, code, _ ->
			brewed += code
			current
		}

		assertEquals(listOf("small_health_potion"), brewed, "level 50 needs a level-50 alchemist")
	}

	@Test
	fun `the batch is capped by what the bank can pay`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val healing = potion(
			"health_potion",
			PotionKind.HEALING,
			recipe = Craft(CraftSkill.ALCHEMY, 1, listOf(SimpleItem("sunflower", 2)), 1),
		)
		val (service, _) = script(
			character,
			startBank = mapOf("sunflower" to 5),
			catalog = potionCatalog(healing),
		)
		val quantities = mutableListOf<Int>()

		service.restockPotions(character, listOf(character)) { current, _, quantity ->
			quantities += quantity
			current
		}

		assertEquals(listOf(2), quantities, "5 sunflowers cover 2 crafts of 2")
	}

	@Test
	fun `pending materials keep the attempt unbrewed`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val healing = potion("health_potion", PotionKind.HEALING)
		val (service, _) = script(
			character,
			startBank = mapOf("sunflower" to 500),
			catalog = potionCatalog(healing),
		)

		val attempt = service.restockPotions(character, listOf(character)) { _, _, _ -> null }

		assertEquals(false, attempt?.brewed, "a delegated material shortfall is reported, not a craft")
	}

	@Test
	fun `a potion whose materials the crew cannot serve is never attempted`() = runTest {
		// The 2026-12-22 deadlock, as in production: Aerith can brew the
		// antidote, the bank holds the bars, but maple_sap needs woodcutting
		// 40 (best crew 28) and glowstem_leaf alchemy 40 (best crew 30).
		val aerith = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
			.copy(alchemyLevel = 30)
		val crew = listOf(
			aerith,
			sampleCharacter(name = "Kepo").copy(woodcuttingLevel = 28),
			sampleCharacter(name = "Tellenn").copy(miningLevel = 35),
		)
		val (service, _, bank) = script(
			aerith,
			startBank = mapOf("antidote" to 12, "strangold_bar" to 40),
			catalog = potionCatalog(antidote()),
			resources = mapOf(
				"maple_sap" to resource("maple_tree", GatheringSkill.WOODCUTTING, 40, drops = listOf("maple_sap")),
				"glowstem_leaf" to resource("glowstem", GatheringSkill.ALCHEMY, 40, drops = listOf("glowstem_leaf")),
			),
			items = mapOf(
				"maple_sap" to material("maple_sap", Craft(CraftSkill.WOODCUTTING, 40, listOf(SimpleItem("maple_wood", 1)), 1)),
			),
		)
		val brews = mutableListOf<Pair<String, Int>>()

		val attempt = service.restockPotions(aerith, crew) { current, code, quantity ->
			brews += code to quantity
			current
		}

		assertEquals(null, attempt)
		assertEquals(emptyList(), brews, "\"maple_sap\" needs woodcutting 40 (best crew 28): nobody can serve the restock")

		// The skip never entered the hysteresis: once above half again (with
		// the materials bank-covered so the gate passes), nothing brews.
		bank["antidote"] = 60
		bank["maple_sap"] = 5
		bank["glowstem_leaf"] = 5
		val second = service.restockPotions(aerith, crew) { _, _, _ -> error("above half and servable, a skipped kind must not refill") }

		assertEquals(null, second)
	}

	@Test
	fun `a potion the crew can serve brews exactly as before the gate`() = runTest {
		// The same antidote, but one crew member covers woodcutting 40, one
		// alchemy 40, and the world exposes maple_tree and glowstem tiles.
		val aerith = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
			.copy(alchemyLevel = 30)
		val crew = listOf(
			aerith,
			sampleCharacter(name = "Kepo").copy(woodcuttingLevel = 40),
			sampleCharacter(name = "Cloud").copy(alchemyLevel = 40),
		)
		val tiles = listOf(resourceTile(901, "maple_tree"), resourceTile(902, "glowstem"))
		val (service, _) = script(
			aerith,
			startBank = mapOf("antidote" to 12, "strangold_bar" to 40),
			catalog = potionCatalog(antidote()),
			resources = mapOf(
				"maple_sap" to resource("maple_tree", GatheringSkill.WOODCUTTING, 40, drops = listOf("maple_sap")),
				"glowstem_leaf" to resource("glowstem", GatheringSkill.ALCHEMY, 40, drops = listOf("glowstem_leaf")),
			),
			world = FakeWorldGraph(WorldGraph(tiles, computeGrids(tiles))),
		)
		val brews = mutableListOf<Triple<String, String, Int>>()

		val attempt = service.restockPotions(aerith, crew) { current, code, quantity ->
			brews += Triple(current.name, code, quantity)
			current
		}

		assertEquals("antidote", attempt?.code)
		assertEquals(20, attempt?.quantity, "no sap or leaf banked: the full pass batch is requested so the ladder acquires ahead")
		assertEquals(true, attempt?.brewed)
		assertEquals(listOf(Triple("Aerith", "antidote", 20)), brews)
	}

	@Test
	fun `a material the bank fully covers is servable even when nobody can produce it`() = runTest {
		// The moon shard has no resource, no recipe the crew covers and no
		// monster dropping it — but the bank pays for exactly one craft.
		val aerith = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val mana = potion(
			"mana_potion",
			PotionKind.OTHER,
			recipe = Craft(CraftSkill.ALCHEMY, 1, listOf(SimpleItem("moon_shard", 3)), 1),
		)
		val (service, _) = script(
			aerith,
			startBank = mapOf("moon_shard" to 3),
			catalog = potionCatalog(mana),
		)
		val brews = mutableListOf<Pair<String, Int>>()

		val attempt = service.restockPotions(aerith, listOf(aerith)) { current, code, quantity ->
			brews += code to quantity
			current
		}

		assertEquals("mana_potion", attempt?.code)
		assertEquals(listOf("mana_potion" to 1), brews, "three banked shards pay one craft: the gate passes, nobody needs to produce them")
	}

	@Test
	fun `a resource with no tiles in the world is not servable at any crew level`() = runTest {
		// The Tellenn/strange_rocks case: the bar's craft (mining 35) is
		// covered and the ore's level too, but the event resource has no
		// tile in the world right now, so nothing can be gathered.
		val aerith = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
			.copy(alchemyLevel = 30)
		val crew = listOf(aerith, sampleCharacter(name = "Tellenn").copy(miningLevel = 35))
		val (service, _) = script(
			aerith,
			startBank = mapOf("antidote" to 12),
			catalog = potionCatalog(antidote()),
			resources = mapOf(
				"strange_ore" to resource("strange_rocks", GatheringSkill.MINING, 30, drops = listOf("strange_ore")),
			),
			items = mapOf(
				"strangold_bar" to material("strangold_bar", Craft(CraftSkill.MINING, 35, listOf(SimpleItem("strange_ore", 1)), 1)),
			),
		)
		val brews = mutableListOf<Pair<String, Int>>()

		val attempt = service.restockPotions(aerith, crew) { current, code, quantity ->
			brews += code to quantity
			current
		}

		assertEquals(null, attempt)
		assertEquals(
			emptyList(),
			brews,
			"\"strangold_bar\" is craftable but \"strange_ore\" has no \"strange_rocks\" tile in the world: not servable",
		)
	}

	@Test
	fun `a monster-dropped material is servable without any gathering level`() = runTest {
		// The fighter's combat-chunk lane supplies monster drops: no crew
		// level gates a chicken wing.
		val aerith = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val elixir = potion(
			"rune_elixir",
			PotionKind.OTHER,
			recipe = Craft(CraftSkill.ALCHEMY, 1, listOf(SimpleItem("chicken_wing", 1)), 1),
		)
		val (service, _) = script(
			aerith,
			startBank = emptyMap(),
			catalog = potionCatalog(elixir),
			items = mapOf("chicken_wing" to material("chicken_wing")),
			monsterDrops = setOf("chicken_wing"),
		)
		val brews = mutableListOf<Pair<String, Int>>()

		val attempt = service.restockPotions(aerith, listOf(aerith)) { current, code, quantity ->
			brews += code to quantity
			current
		}

		assertEquals("rune_elixir", attempt?.code)
		assertEquals(listOf("rune_elixir" to 20), brews, "no wing banked: the full batch is requested, the fighter supplies the drops")
	}

}
