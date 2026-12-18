package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.EquipActionData
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.EquipmentItem
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.simulation.BattleEngine
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TaskGearServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val bankTile = tile(4, 5, 271, "Bank", "bank")

	/** The fighter fixture: base body stats, dressed per test. */
	private val cloud = sampleCharacter(name = "Cloud").copy(attackFire = 12, initiative = 10)

	private val chicken = monster(hp = 10, attackFire = 1)

	/** A [GameApi] scripting the gear flow: bank stock, item catalog, the bank tile and actions. */
	private fun script(
		stock: Map<String, Int>,
		items: Map<String, Item>,
		character: Character,
		monster: Monster = chicken,
	): Pair<TaskGearService, MutableList<Pair<String, String?>>> {
		val requests = mutableListOf<Pair<String, String?>>()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(
							data = stock.entries.map { SimpleItem(it.key, it.value) },
							total = stock.size,
							page = 1,
							size = 100,
							pages = 1,
						),
					),
				)

				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Item.serializer()),
							GameEnvelope(items[code] ?: error("unexpected item: $code")),
						),
					)
				}

				path == "characters/Cloud" -> respond(
					envelope(Character.serializer(), character),
				)

				path == "monsters/${monster.code}" -> respond(
					envelope(Monster.serializer(), monster),
				)

				path == "maps" -> respond(page(bankTile))

				path == "my/Cloud/action/move" -> respond(
					envelope(
						MoveActionData.serializer(),
						MoveActionData(cooldown(), destination = bankTile, path = emptyList(), character = character),
					),
				)

				path == "my/Cloud/action/bank/withdraw/item" -> respond(
					envelope(
						BankItemActionData.serializer(),
						BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = character),
					),
				)

				path == "my/Cloud/action/equip" -> respond(
					envelope(
						EquipActionData.serializer(),
						EquipActionData(
							cooldown(),
							items = emptyList(),
							character = character.copy(
								// the replaced gear lands in the inventory, so banking follows
								inventory = listOf(
									character.weaponSlot,
									character.helmetSlot,
									character.bodyArmorSlot,
								).filter { it.isNotBlank() }.mapIndexed { index, code ->
									InventorySlot(slot = index, code = code, quantity = 1)
								},
							),
						),
					),
				)

				path == "my/Cloud/action/bank/deposit/item" -> respond(
					envelope(
						BankItemActionData.serializer(),
						BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = character),
					),
				)

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val movement = MovementService(gameApi, emptyWorld())
		val bankService = BankService(gameApi, PassthroughBankState(gameApi))
		val service = TaskGearService(gameApi, movement, bankService, EquipmentService(gameApi))
		return service to requests
	}

	@Test
	fun `wisdom gear from the bank is withdrawn, equipped and the old piece banked`() = runTest {
		val (service, requests) = script(
			stock = mapOf("wise_hat" to 1),
			items = mapOf(
				"wise_hat" to gear("wise_hat", "helmet", effects = listOf(SimpleEffect("wisdom", 3, "Wise."))),
				"cap" to gear("cap", "helmet"),
			),
			character = cloud.copy(helmetSlot = "cap"),
		)

		val after = service.equipWisdomGear(cloud.copy(helmetSlot = "cap"))

		assertEquals(
			listOf(
				"my/bank/items",
				"items/wise_hat",
				"items/cap",
				// one bank trip: walk, withdraw, equip, deposit the replaced cap
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/bank/withdraw/item",
				"my/Cloud/action/equip",
				"my/Cloud/action/bank/deposit/item",
			),
			requests.map { it.first },
		)
		assertEquals("""[{"code":"wise_hat","quantity":1}]""", requests.first { it.first.endsWith("withdraw/item") }.second)
		assertEquals("""[{"code":"wise_hat","slot":"helmet"}]""", requests.first { it.first.endsWith("/equip") }.second)
		assertEquals("Cloud", after.name)
	}

	@Test
	fun `wisdom artifacts from the bank fill distinct artifact slots`() = runTest {
		val items = mapOf(
			"wise_idol" to gear("wise_idol", "artifact", effects = listOf(SimpleEffect("wisdom", 8, "Wise."))),
			"sage_charm" to gear("sage_charm", "artifact", effects = listOf(SimpleEffect("wisdom", 5, "Sage."))),
		)
		val (service, requests) = script(
			stock = mapOf("wise_idol" to 1, "sage_charm" to 1),
			items = items,
			character = cloud,
		)

		service.equipWisdomGear(cloud)

		assertEquals(
			"""[{"code":"wise_idol","quantity":1},{"code":"sage_charm","quantity":1}]""",
			requests.first { it.first.endsWith("withdraw/item") }.second,
		)
		assertEquals(
			"""[{"code":"wise_idol","slot":"artifact1"},{"code":"sage_charm","slot":"artifact2"}]""",
			requests.first { it.first.endsWith("/equip") }.second,
		)
	}

	@Test
	fun `several copies of one artifact fill only one artifact slot`() = runTest {
		val items = mapOf(
			"wise_idol" to gear("wise_idol", "artifact", effects = listOf(SimpleEffect("wisdom", 8, "Wise."))),
		)
		val (service, requests) = script(stock = mapOf("wise_idol" to 3), items = items, character = cloud)

		service.equipWisdomGear(cloud)

		assertEquals(
			"""[{"code":"wise_idol","quantity":1}]""",
			requests.first { it.first.endsWith("withdraw/item") }.second,
			"one unit, never the whole stock",
		)
		assertEquals("""[{"code":"wise_idol","slot":"artifact1"}]""", requests.first { it.first.endsWith("/equip") }.second)
	}

	@Test
	fun `an artifact already worn is never equipped in another slot`() = runTest {
		val items = mapOf(
			"wise_idol" to gear("wise_idol", "artifact", effects = listOf(SimpleEffect("wisdom", 8, "Wise."))),
		)
		val dressed = cloud.copy(artifact3Slot = "wise_idol")
		val (service, requests) = script(stock = mapOf("wise_idol" to 1), items = items, character = dressed)

		service.equipWisdomGear(dressed)

		assertTrue(
			requests.none { it.first.endsWith("/equip") || it.first.endsWith("withdraw/item") },
			"the only artifact is already worn somewhere",
		)
	}

	@Test
	fun `an artifact above the character's level is skipped`() = runTest {
		val items = mapOf("elder_idol" to gear("elder_idol", "artifact", level = 9))
		val (service, requests) = script(stock = mapOf("elder_idol" to 1), items = items, character = cloud)

		service.equipWisdomGear(cloud)

		assertTrue(requests.none { it.first.endsWith("/equip") }, "level 9 on a level 1 character")
	}

	@Test
	fun `an artifact no better than the worn one is a no-op`() = runTest {
		val items = mapOf(
			"plain_idol" to gear("plain_idol", "artifact"),
			"wise_idol" to gear("wise_idol", "artifact", effects = listOf(SimpleEffect("wisdom", 8, "Wise."))),
		)
		val dressed = cloud.copy(artifact1Slot = "wise_idol")
		val (service, requests) = script(stock = mapOf("plain_idol" to 1), items = items, character = dressed)

		service.equipWisdomGear(dressed)

		assertEquals(1, requests.count { it.first == "my/bank/items" }, "one cheap re-check")
		assertTrue(requests.none { it.first.endsWith("/equip") || it.first.endsWith("withdraw/item") })
	}

	@Test
	fun `nothing in the bank beats what is worn — full no-op`() = runTest {
		val (service, requests) = script(
			stock = emptyMap(),
			items = emptyMap(),
			character = cloud,
		)

		service.equipWisdomGear(cloud)

		assertEquals(listOf("my/bank/items"), requests.map { it.first }, "no bank trip, no actions — just the cheap re-check")
	}

	@Test
	fun `the fighter wears the wisdom sword when it kills just as fast`() = runTest {
		val items = mapOf(
			"wise_sword" to gear("wise_sword", "weapon", effects = listOf(SimpleEffect("wisdom", 5, "Wise blade."))),
			"sharp_sword" to gear("sharp_sword", "weapon", effects = listOf(SimpleEffect("attack_fire", 20, "Sharp blade."))),
			"wooden_stick" to gear("wooden_stick", "weapon"),
		)
		val (service, requests) = script(
			stock = mapOf("wise_sword" to 1, "sharp_sword" to 1),
			items = items,
			character = cloud,
		)

		service.equipFightGear(cloud, "chicken")

		// Both sets one-shot the chicken (12 vs 32 attack, 10 HP), so the mean
		// turns to win tie at 1.0 — the wisdom set wins the tie.
		assertEquals(
			"""[{"code":"wise_sword","slot":"weapon"}]""",
			requests.first { it.first.endsWith("/equip") }.second,
		)
	}

	@Test
	fun `the fighter keeps combat gear when wisdom would slow the kills`() = runTest {
		val items = mapOf(
			// All of the fixture's attack comes from the worn sword: taking it
			// off for wisdom gear drops the attack to zero — no wins at all.
			"iron_sword" to gear("iron_sword", "weapon", effects = listOf(SimpleEffect("attack_fire", 12, "Iron."))),
			"wise_sword" to gear("wise_sword", "weapon", effects = listOf(SimpleEffect("wisdom", 5, "Wise blade."))),
		)
		val (service, requests) = script(
			stock = mapOf("wise_sword" to 1),
			items = items,
			character = cloud.copy(weaponSlot = "iron_sword"),
		)

		service.equipFightGear(cloud.copy(weaponSlot = "iron_sword"), "chicken")

		assertTrue(
			requests.none { it.first.endsWith("/equip") || it.first.endsWith("withdraw/item") },
			"the wisdom set loses every battle — the (empty) combat set keeps the iron sword on",
		)
	}

	@Test
	fun `the fighter wears a wisdom artifact when it kills just as fast`() = runTest {
		val items = mapOf(
			"wise_idol" to gear("wise_idol", "artifact", effects = listOf(SimpleEffect("wisdom", 5, "Wise."))),
			"battle_idol" to gear("battle_idol", "artifact", effects = listOf(SimpleEffect("attack_fire", 20, "Sharp."))),
		)
		val (service, requests) = script(
			stock = mapOf("wise_idol" to 1, "battle_idol" to 1),
			items = items,
			character = cloud,
		)

		service.equipFightGear(cloud, "chicken")

		// Both sets one-shot the 10 HP chicken, so mean turns tie at 1.0 and wisdom wins.
		assertEquals(
			"""[{"code":"wise_idol","slot":"artifact1"}]""",
			requests.first { it.first.endsWith("/equip") }.second,
		)
	}

	@Test
	fun `the fighter keeps the combat artifact when wisdom would slow the kills`() = runTest {
		val items = mapOf(
			"wise_idol" to gear("wise_idol", "artifact", effects = listOf(SimpleEffect("wisdom", 5, "Wise."))),
			"battle_idol" to gear("battle_idol", "artifact", effects = listOf(SimpleEffect("attack_fire", 20, "Sharp."))),
		)
		val (service, requests) = script(
			stock = mapOf("wise_idol" to 1, "battle_idol" to 1),
			items = items,
			character = cloud,
			monster = monster(hp = 40, attackFire = 1),
		)

		service.equipFightGear(cloud, "chicken")

		// 12 attack needs 4 turns on 40 HP, the +20 idol needs 2: wisdom is too slow.
		assertEquals(
			"""[{"code":"battle_idol","slot":"artifact1"}]""",
			requests.first { it.first.endsWith("/equip") }.second,
		)
	}

	@Test
	fun `raid gear scores artifacts for combat, never wisdom`() = runTest {
		val items = mapOf(
			"wise_idol" to gear("wise_idol", "artifact", effects = listOf(SimpleEffect("wisdom", 5, "Wise."))),
			"battle_idol" to gear("battle_idol", "artifact", effects = listOf(SimpleEffect("attack_fire", 20, "Sharp."))),
		)
		val (service, requests) = script(
			stock = mapOf("wise_idol" to 1, "battle_idol" to 1),
			items = items,
			character = cloud,
		)

		service.equipCombatGear(cloud)

		assertEquals(
			"""[{"code":"battle_idol","slot":"artifact1"}]""",
			requests.first { it.first.endsWith("/equip") }.second,
		)
	}

	@Test
	fun `the fighter ranks combat gear against the monster's resistances`() = runTest {
		val items = mapOf(
			"fire_sword" to gear("fire_sword", "weapon", effects = listOf(SimpleEffect("attack_fire", 30, "Blazing."))),
			"earth_sword" to gear("earth_sword", "weapon", effects = listOf(SimpleEffect("attack_earth", 20, "Earthy."))),
		)
		val stoneChicken = monster(hp = 10, attackFire = 1, resFire = 100)
		val (service, requests) = script(
			stock = mapOf("fire_sword" to 1, "earth_sword" to 1),
			items = items,
			character = cloud,
			monster = stoneChicken,
		)

		service.equipFightGear(cloud, "chicken")

		assertEquals(
			"""[{"code":"earth_sword","slot":"weapon"}]""",
			requests.first { it.first.endsWith("/equip") }.second,
			"the fire sword has the higher raw score, but the monster is immune to fire",
		)
	}

	@Test
	fun `the report's mean turns to win is one per one-shot kill and zero on losses`() = runTest {
		val oneShot = BattleEngine.runSimulation(
			character = sampleCharacter(name = "Cloud").copy(attackFire = 100, initiative = 10),
			monster = chicken,
			iterations = 20,
		)
		assertEquals(100.0, oneShot.winRate)
		assertEquals(1.0, oneShot.turnsToWinMean)

		val hopeless = BattleEngine.runSimulation(
			character = sampleCharacter(name = "Cloud"),
			monster = monster(hp = 10_000, attackFire = 50, resFire = 50),
			iterations = 5,
		)
		assertEquals(0.0, hopeless.winRate)
		assertEquals(0.0, hopeless.turnsToWinMean, "no wins, no turns to win")
	}

	// --- fixtures ---

	private fun gear(code: String, type: String, effects: List<SimpleEffect> = emptyList(), level: Int = 1) = Item(
		name = code,
		code = code,
		level = level,
		type = type,
		subtype = "",
		description = "A scripted piece of gear.",
		tradeable = true,
		effects = effects,
	)

	private fun monster(hp: Int, attackFire: Int, resFire: Int = 0, resEarth: Int = 0, resWater: Int = 0, resAir: Int = 0) = Monster(
		name = "Chicken",
		code = "chicken",
		level = 1,
		type = MonsterType.NORMAL,
		hp = hp,
		attackFire = attackFire,
		attackEarth = 0,
		attackWater = 0,
		attackAir = 0,
		resFire = resFire,
		resEarth = resEarth,
		resWater = resWater,
		resAir = resAir,
		criticalStrike = 0,
		initiative = 0,
		minGold = 1,
		maxGold = 2,
		drops = emptyList(),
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
