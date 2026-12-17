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
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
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

	private fun item(code: String, effect: SimpleEffect) = Item(
		name = code,
		code = code,
		level = 1,
		type = "consumable",
		subtype = "potion",
		description = "A consumable.",
		effects = listOf(effect),
		tradeable = true,
	)

	private fun recall() = item("recall_potion", SimpleEffect("teleport", 271, "Teleports to map ID 271."))
	private fun forestBank() = item("forest_bank_potion", SimpleEffect("teleport", 955, "Teleports to map ID 955."))
	private fun apple() = item("apple", SimpleEffect("heal", 50, "Restores 50 HP."))
	private fun chicken() = item("cooked_chicken", SimpleEffect("heal", 80, "Restores 80 HP."))

	private fun food(code: String, heal: Int, recipe: Craft? = null) = Item(
		name = code,
		code = code,
		level = 1,
		type = "consumable",
		subtype = "food",
		description = "A food.",
		effects = listOf(SimpleEffect("heal", heal, "Restores $heal HP.")),
		craft = recipe,
		tradeable = true,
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
	 * [startBank] (kept in sync by deposit/withdraw), and a move parks the
	 * character on [bankTile]. Captures each request's path and body.
	 */
	private fun script(
		character: Character,
		startBank: Map<String, Int>,
		catalog: ConsumableCatalog,
	): Pair<ConsumableStockService, MutableList<Pair<String, String?>>> {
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
		val service = ConsumableStockService(BankService(gameApi, PassthroughBankState(gameApi), catalog), MovementService(gameApi, emptyWorld()), catalog)
		return service to requests
	}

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
	fun `a potion under half its target is brewed up to the batch`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val healing = potion("health_potion", PotionKind.HEALING)
		val (service, _) = script(
			character,
			startBank = mapOf("health_potion" to 10, "sunflower" to 500),
			catalog = potionCatalog(healing),
		)
		val brews = mutableListOf<Triple<String, String, Int>>()

		val attempt = service.restockPotions(character) { current, code, quantity ->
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

		val attempt = service.restockPotions(character) { _, _, _ -> error("nothing should brew at half") }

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

		service.restockPotions(character) { current, code, _ ->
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

		service.restockPotions(character) { current, code, _ ->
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

		service.restockPotions(character) { current, code, _ ->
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

		service.restockPotions(character) { current, _, quantity ->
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

		val attempt = service.restockPotions(character) { _, _, _ -> null }

		assertEquals(false, attempt?.brewed, "a delegated material shortfall is reported, not a craft")
	}

	@Test
	fun `banked ingredients are cooked into food, highest heal first`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
			.copy(cookingLevel = 20)
		val wolf = food("cooked_wolf_meat", 200, Craft(CraftSkill.COOKING, 15, listOf(SimpleItem("raw_wolf_meat", 1)), 1))
		val gudgeon = food("cooked_gudgeon", 75, Craft(CraftSkill.COOKING, 1, listOf(SimpleItem("gudgeon", 1)), 1))
		val (service, _) = script(
			character,
			startBank = mapOf("raw_wolf_meat" to 5, "gudgeon" to 500),
			catalog = catalog(wolf, gudgeon),
		)
		val cooks = mutableListOf<Pair<String, Int>>()

		val attempt = service.restockFood(character) { current, code, quantity ->
			cooks += code to quantity
			current
		}

		assertEquals("cooked_wolf_meat", attempt?.code, "the bank's ingredients make the higher-heal recipe the pick")
		assertEquals(5, attempt?.quantity, "the batch is capped by the 5 banked units")
		assertEquals(true, attempt?.cooked)
		assertEquals(listOf("cooked_wolf_meat" to 5), cooks)
	}

	@Test
	fun `a food above her cooking level is skipped`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
			.copy(cookingLevel = 10)
		val wolf = food("cooked_wolf_meat", 200, Craft(CraftSkill.COOKING, 15, listOf(SimpleItem("raw_wolf_meat", 1)), 1))
		val gudgeon = food("cooked_gudgeon", 75, Craft(CraftSkill.COOKING, 1, listOf(SimpleItem("gudgeon", 1)), 1))
		val (service, _) = script(
			character,
			startBank = mapOf("raw_wolf_meat" to 5, "gudgeon" to 5),
			catalog = catalog(wolf, gudgeon),
		)
		val cooks = mutableListOf<String>()

		service.restockFood(character) { current, code, _ ->
			cooks += code
			current
		}

		assertEquals(listOf("cooked_gudgeon"), cooks, "cooking 15 needs a level-15 cook")
	}

	@Test
	fun `pending ingredients keep the food attempt uncooked`() = runTest {
		val character = sampleCharacter(name = "Aerith", x = bankTile.x, y = bankTile.y, mapId = bankTile.mapId)
		val gudgeon = food("cooked_gudgeon", 75, Craft(CraftSkill.COOKING, 1, listOf(SimpleItem("gudgeon", 1)), 1))
		val (service, _) = script(
			character,
			startBank = mapOf("gudgeon" to 5),
			catalog = catalog(gudgeon),
		)

		val attempt = service.restockFood(character) { _, _, _ -> null }

		assertEquals(false, attempt?.cooked, "a pending material shortfall is reported, not a cook")
	}
}
