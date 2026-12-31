package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.combat.CharacterFight
import com.tellenn.artifacts.api.model.combat.CharacterMultiFightResult
import com.tellenn.artifacts.api.model.combat.FightActionData
import com.tellenn.artifacts.api.model.combat.FightResult
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.map.MapContent
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.map.MapInteraction
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.support.FakeWorldGraph
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.sampleCharacter
import com.tellenn.artifacts.world.WorldGraph
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RoamingCombatServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val start = tile(0, 0, 1, "Start", null)
	private val nearChicken = tile(1, 0, 400, "Chicken spot", "chicken")
	private val farChicken = tile(20, 20, 401, "Far chicken", "chicken")
	private val bank = tile(4, 5, 271, "Bank", null).copy(
		interactions = MapInteraction(content = MapContent(type = MapContentType.BANK, code = "bank")),
	)

	private fun tile(x: Int, y: Int, mapId: Int, name: String, monsterCode: String?): GameMap = GameMap(
		mapId = mapId,
		name = name,
		skin = "tiles",
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
		interactions = MapInteraction(
			content = monsterCode?.let { MapContent(type = MapContentType.MONSTER, code = it) },
		),
	)

	private fun monster(
		code: String,
		level: Int = 1,
		hp: Int = 10,
		attack: Int = 1,
		type: MonsterType = MonsterType.NORMAL,
	): Monster = Monster(
		name = code,
		code = code,
		level = level,
		type = type,
		hp = hp,
		attackFire = attack, attackEarth = 0, attackWater = 0, attackAir = 0,
		resFire = 0, resEarth = 0, resWater = 0, resAir = 0,
		criticalStrike = 0,
		initiative = 0,
		effects = emptyList(),
		minGold = 0,
		maxGold = 0,
		drops = listOf(DropRate(code = "chicken_wing", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-08T00:00:00Z",
		expiration = "2026-12-08T00:00:01Z",
	)

	/** Minimal mirror of the move request body, for routing the mock's response. */
	@Serializable
	private data class MoveRequestProbe(
		val x: Int,
		val y: Int,
		@SerialName("map_id") val mapId: Int? = null,
	)

	/**
	 * A scripted [GameApi] with a REAL bank and bag: fights add [dropsPerFight]
	 * units of the target, deposits move the bag into the bank. The world graph
	 * holds [tiles] in one grid, so travel is a single walk per leg.
	 */
	private fun script(
		fighter: Character,
		monsters: List<Monster>,
		tiles: List<GameMap>,
		dropsPerFight: Int = 3,
		items: Map<String, Item> = emptyMap(),
	): Pair<RoamingCombatService, MutableList<String>> {
		val requests = mutableListOf<String>()
		var state = fighter
		var carried = 0
		val bankStock = mutableMapOf<String, Int>()

		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path
			when {
				path.startsWith("monsters/") -> {
					val code = path.removePrefix("monsters/")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Monster.serializer()),
							GameEnvelope(monsters.first { it.code == code }),
						),
					)
				}

				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Item.serializer()),
							GameEnvelope(items.getValue(code)),
						),
					)
				}

				path == "monsters" -> {
					val drop = request.url.parameters["drop"]
					val matching = monsters.filter { monster -> drop == null || monster.drops.any { it.code == drop } }
					respond(
						json.encodeToString(
							DataPage.serializer(Monster.serializer()),
							DataPage(data = matching, total = matching.size, page = 1, size = 100, pages = 1),
						),
					)
				}

				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(
							data = bankStock.map { SimpleItem(it.key, it.value) },
							total = bankStock.size, page = 1, size = 100, pages = 1,
						),
					),
				)

				path == "maps" -> {
					check(request.url.parameters["content_type"] == "bank") { "unexpected maps query: ${request.url.parameters}" }
					respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = listOf(bank), total = 1, page = 1, size = 100, pages = 1),
						),
					)
				}

				path == "my/Cloud/action/move" -> {
					val body = checkNotNull((request.body as? TextContent)?.text) { "a move must carry a body" }
					val probe = json.decodeFromString(MoveRequestProbe.serializer(), body)
					val destination = (tiles + bank).first { it.x == probe.x && it.y == probe.y }
					state = state.copy(x = destination.x, y = destination.y, mapId = destination.mapId)
					respond(
						json.encodeToString(
							GameEnvelope.serializer(MoveActionData.serializer()),
							GameEnvelope(MoveActionData(cooldown(), destination, emptyList(), state)),
						),
					)
				}

				path == "my/Cloud/action/fight" -> {
					carried += dropsPerFight
					state = state.copy(
						hp = state.maxHp,
						inventory = listOf(InventorySlot(slot = 0, code = "chicken_wing", quantity = carried)),
					)
					respond(
						json.encodeToString(
							GameEnvelope.serializer(FightActionData.serializer()),
							GameEnvelope(
								FightActionData(
									cooldown = cooldown(),
									fight = CharacterFight(
										result = FightResult.WIN,
										turns = 3,
										opponent = "chicken",
										logs = emptyList(),
										characters = listOf(
											CharacterMultiFightResult("Cloud", xp = 1, gold = 0, drops = emptyList(), finalHp = state.hp),
										),
									),
									characters = listOf(state),
								),
							),
						),
					)
				}

				path == "my/Cloud/action/bank/deposit/item" -> {
					val body = checkNotNull((request.body as? TextContent)?.text)
					json.decodeFromString(ListSerializer(SimpleItem.serializer()), body).forEach { deposited ->
						bankStock.merge(deposited.code, deposited.quantity, Int::plus)
					}
					carried = 0
					state = state.copy(inventory = emptyList())
					respond(
						json.encodeToString(
							GameEnvelope.serializer(BankItemActionData.serializer()),
							GameEnvelope(BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = state)),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val movement = MovementService(gameApi, FakeWorldGraph(WorldGraph(tiles + bank, (tiles + bank).associate { it.mapId to 0 })))
		val service = RoamingCombatService(
			gameApi,
			movement,
			CombatService(gameApi, movement),
			BankService(gameApi, PassthroughBankState(gameApi)),
			TaskGearService(gameApi, movement, BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)),
			FakeWorldGraph(WorldGraph(tiles + bank, (tiles + bank).associate { it.mapId to 0 })),
			BankErrand(movement, BankService(gameApi, PassthroughBankState(gameApi))),
		)
		return service to requests
	}

	private fun fighter(): Character = sampleCharacter(name = "Cloud").copy(attackFire = 500, hp = 100, maxHp = 100)

	@Test
	fun `grinds the nearest monster dropping the item and banks the loot`() = runTest {
		val (service, requests) = script(fighter(), listOf(monster("chicken")), listOf(start, nearChicken, farChicken))

		val after = service.grind(fighter(), "chicken_wing", quantity = 5)

		assertEquals(
			listOf(
				"monsters",                 // resolve who drops it
				"my/bank/items",            // equip-combat-gear's cheap bank re-check (empty)
				"my/Cloud/action/move",     // walk to the NEAREST chicken
				"my/Cloud/action/fight",    // 3 wings
				"my/Cloud/action/fight",    // 6 wings: quota met
				"my/Cloud/action/move",     // bank the loot
				"my/Cloud/action/bank/deposit/item",
			),
			requests,
		)
		assertTrue(after.inventory.isEmpty(), "the pass ends emptied at the bank")
	}

	@Test
	fun `grinding reports every fight and bank trip to the caller`() = runTest {
		val (service, _) = script(fighter(), listOf(monster("chicken")), listOf(start, nearChicken, farChicken))
		val seen = mutableListOf<Int>()

		service.grind(
			fighter(),
			"chicken_wing",
			quantity = 5,
			onProgress = { seen += InventoryFill.carried(it, "chicken_wing") },
		)

		assertEquals(listOf(3, 6, 0), seen, "the loot climbs per fight and empties at the final bank")
	}

	@Test
	fun `a boss is never a roam target`() = runTest {
		val (service, requests) = script(
			fighter(),
			listOf(monster("chicken", type = MonsterType.BOSS)),
			listOf(start, nearChicken),
		)

		val failure = assertFailsWith<IllegalStateException> {
			service.grind(fighter(), "chicken_wing", quantity = 1)
		}
		assertTrue(failure.message!!.startsWith("No winnable monster dropping \"chicken_wing\""))
		assertTrue(requests.none { it.contains("/action/") }, "no action fires on a dead plan: $requests")
	}

	@Test
	fun `an unwinnable monster fails the grind before any move`() = runTest {
		val weak = fighter().copy(attackFire = 0)
		val (service, requests) = script(
			weak,
			listOf(monster("chicken", hp = 10_000, attack = 100)),
			listOf(start, nearChicken),
		)

		val failure = assertFailsWith<IllegalStateException> {
			service.grind(weak, "chicken_wing", quantity = 1)
		}
		assertTrue(failure.message!!.startsWith("No winnable monster dropping \"chicken_wing\""))
		assertTrue(requests.none { it.contains("/action/") }, "the gate fires before any travel: $requests")
	}

	@Test
	fun `the roam gate fights with the equipped potions, like the simulation endpoint`() = runTest {
		val tough = monster("chicken", hp = 25, attack = 60)
		val plain = fighter().copy(attackFire = 10)
		val (withoutPotion, _) = script(plain, listOf(tough), listOf(start, nearChicken))

		assertFailsWith<IllegalStateException> {
			withoutPotion.grind(plain, "chicken_wing", quantity = 1)
		}

		val potion = Item(
			name = "Fire Boost Potion",
			code = "fire_boost_potion",
			level = 1,
			type = "utility",
			subtype = "potion",
			description = "",
			effects = listOf(SimpleEffect("boost_dmg_fire", 200, "")),
			tradeable = true,
		)
		val boosted = plain.copy(utility1Slot = "fire_boost_potion", utility1SlotQuantity = 1)
		val (withPotion, _) = script(
			boosted,
			listOf(tough),
			listOf(start, nearChicken),
			items = mapOf("fire_boost_potion" to potion),
		)

		withPotion.grind(boosted, "chicken_wing", quantity = 1)
	}

	@Test
	fun `grinds one specific monster for a named drop and banks the loot`() = runTest {
		val (service, requests) = script(fighter(), listOf(monster("chicken")), listOf(start, nearChicken, farChicken))

		val after = service.grindMonster(fighter(), "chicken", "chicken_wing", quantity = 5)

		assertEquals(
			listOf(
				"monsters/chicken",          // the ordered monster
				"my/bank/items",             // equip-combat-gear's cheap bank re-check (empty)
				"my/Cloud/action/move",       // walk to its nearest tile
				"my/Cloud/action/fight",      // 3 wings
				"my/Cloud/action/fight",      // 6 wings: quota met
				"my/Cloud/action/move",       // bank the loot
				"my/Cloud/action/bank/deposit/item",
			),
			requests,
		)
		assertTrue(after.inventory.isEmpty(), "the pass ends emptied at the bank")
	}

	@Test
	fun `grinding a monster that does not drop the item fails before any move`() = runTest {
		val (service, requests) = script(fighter(), listOf(monster("chicken")), listOf(start, nearChicken))

		val failure = assertFailsWith<IllegalStateException> {
			service.grindMonster(fighter(), "chicken", "wolf_fang", quantity = 1)
		}
		assertTrue(failure.message!!.contains("does not drop"))
		assertTrue(requests.none { it.contains("/action/") }, "no action fires: $requests")
	}

	@Test
	fun `fights one specific monster once and banks the loot`() = runTest {
		val (service, requests) = script(fighter(), listOf(monster("chicken")), listOf(start, nearChicken, farChicken))

		val after = service.fightOnce(fighter(), "chicken")

		assertEquals(
			listOf(
				"monsters/chicken",
				"my/bank/items",
				"my/Cloud/action/move",
				"my/Cloud/action/fight",
				"my/Cloud/action/move",
				"my/Cloud/action/bank/deposit/item",
			),
			requests,
		)
		assertTrue(after.inventory.isEmpty())
	}
}
