package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.EquipActionData
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.RestActionData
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
import com.tellenn.artifacts.crew.GroupFightRole
import com.tellenn.artifacts.simulation.BattleEngine
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TaskGearServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val bankTile = tile(4, 5, 271, "Bank", "bank")

	/** The fighter fixture: base body stats, dressed per test. */
	private val cloud = sampleCharacter(name = "Cloud").copy(attackFire = 12, initiative = 10)

	private val chicken = monster(hp = 10, attackFire = 1)

	/**
	 * A [GameApi] scripting the gear flow: bank stock, item catalog, the bank
	 * tile and actions. A rest heals [character] to full (the recovery's
	 * visible action — no food is ever carried here), and the first
	 * [equipRefusals] equip calls are answered with the game's 483 unequip
	 * refusal instead of succeeding. When [stealFirstWithdrawal] is set, the
	 * first withdrawal is answered with the game's 478 stock-shortfall
	 * refusal and the requested code leaves the stock — exactly what another
	 * character taking the last copy of a banked item looks like.
	 */
	private fun script(
		stock: Map<String, Int>,
		items: Map<String, Item>,
		character: Character,
		monster: Monster = chicken,
		equipRefusals: Int = 0,
		stealFirstWithdrawal: Boolean = false,
	): Pair<TaskGearService, MutableList<Pair<String, String?>>> {
		val requests = mutableListOf<Pair<String, String?>>()
		var equipsRefused = 0
		var withdrawalsStolen = 0
		val liveStock = stock.toMutableMap()
		val name = character.name
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(
							data = liveStock.entries.map { SimpleItem(it.key, it.value) },
							total = liveStock.size,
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

				path == "characters/$name" -> respond(
					envelope(Character.serializer(), character),
				)

				path == "monsters/${monster.code}" -> respond(
					envelope(Monster.serializer(), monster),
				)

				path == "maps" -> respond(page(bankTile))

				path == "my/$name/action/move" -> respond(
					envelope(
						MoveActionData.serializer(),
						MoveActionData(cooldown(), destination = bankTile, path = emptyList(), character = character),
					),
				)

				path == "my/$name/action/rest" -> respond(
					envelope(
						RestActionData.serializer(),
						RestActionData(
							cooldown(),
							hpRestored = character.maxHp - character.hp,
							character = character.copy(hp = character.maxHp),
						),
					),
				)

				path == "my/$name/action/bank/withdraw/item" ->
					if (stealFirstWithdrawal && withdrawalsStolen == 0) {
						withdrawalsStolen += 1
						Regex("\"code\":\"(\\w+)\"").find(body ?: "")!!.groupValues[1]
							.let { stolen -> liveStock.remove(stolen) }
						respond(
							"""{"error":{"code":478,"message":"Item not found in bank."}}""",
							HttpStatusCode(478, "Item not found"),
						)
					} else {
						respond(
							envelope(
								BankItemActionData.serializer(),
								BankItemActionData(cooldown(), items = emptyList(), bank = emptyList(), character = character),
							),
						)
					}

				path == "my/$name/action/equip" -> if (equipsRefused < equipRefusals) {
					equipsRefused += 1
					respond(
						"""{"error":{"code":483,"message":"The character does not have enough HP to unequip this item."}}""",
						HttpStatusCode(483, "Not enough HP"),
					)
				} else {
					respond(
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
				}

				path == "my/$name/action/bank/deposit/item" -> respond(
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
		val service = TaskGearService(gameApi, movement, bankService, EquipmentService(gameApi), CombatService(gameApi, movement))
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
	fun `a wounded character is recovered to full before the gear swap bank trip`() = runTest {
		val wounded = cloud.copy(helmetSlot = "cap", hp = 40, maxHp = 100)
		val items = mapOf(
			"wise_hat" to gear("wise_hat", "helmet", effects = listOf(SimpleEffect("wisdom", 3, "Wise."))),
			"cap" to gear("cap", "helmet"),
		)
		val (service, requests) = script(stock = mapOf("wise_hat" to 1), items = items, character = wounded)

		service.equipWisdomGear(wounded)

		// The recovery (a rest: the wounded fixture carries no food) must come
		// before the bank trip, so the unequip the swap implies can never be
		// refused for missing HP.
		assertEquals(
			listOf(
				"my/bank/items",
				"items/wise_hat",
				"items/cap",
				"my/Cloud/action/rest",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/bank/withdraw/item",
				"my/Cloud/action/equip",
				"my/Cloud/action/bank/deposit/item",
			),
			requests.map { it.first },
		)
	}

	@Test
	fun `a full-HP character gears up without any recovery call`() = runTest {
		val items = mapOf(
			"wise_hat" to gear("wise_hat", "helmet", effects = listOf(SimpleEffect("wisdom", 3, "Wise."))),
			"cap" to gear("cap", "helmet"),
		)
		val dressed = cloud.copy(helmetSlot = "cap")
		val (service, requests) = script(stock = mapOf("wise_hat" to 1), items = items, character = dressed)

		service.equipWisdomGear(dressed)

		assertTrue(
			requests.none { it.first.endsWith("/action/rest") || it.first.endsWith("/action/use") },
			"nothing to recover at full HP: no eat, no rest",
		)
		assertEquals(1, requests.count { it.first.endsWith("/equip") }, "the equip itself proceeds as before")
	}

	@Test
	fun `a wounded character with nothing to equip does not recover either`() = runTest {
		val wounded = cloud.copy(hp = 40, maxHp = 100)
		val (service, requests) = script(stock = emptyMap(), items = emptyMap(), character = wounded)

		val after = service.equipWisdomGear(wounded)

		assertEquals(listOf("my/bank/items"), requests.map { it.first }, "no gear change: no rest, no bank trip")
		assertEquals(wounded, after)
	}

	@Test
	fun `an equip refused for missing HP is recovered and retried once`() = runTest {
		val items = mapOf(
			"wise_hat" to gear("wise_hat", "helmet", effects = listOf(SimpleEffect("wisdom", 3, "Wise."))),
			"cap" to gear("cap", "helmet"),
		)
		// The snapshot the pass carries is at full HP (so no pre-trip
		// recovery), but the snapshots the bank trip returns are wounded —
		// the game then refuses the equip, and the defensive path must
		// recover from the wounded snapshot and retry.
		val (service, requests) = script(
			stock = mapOf("wise_hat" to 1),
			items = items,
			character = cloud.copy(helmetSlot = "cap", hp = 40, maxHp = 100),
			equipRefusals = 1,
		)

		val after = service.equipWisdomGear(cloud.copy(helmetSlot = "cap"))

		val paths = requests.map { it.first }
		assertEquals(2, paths.count { it.endsWith("/equip") }, "the refused equip plus its one retry")
		assertEquals(1, paths.count { it.endsWith("/action/rest") }, "exactly one recovery, between the two equips")
		assertTrue(
			paths.indexOfFirst { it.endsWith("/equip") } < paths.indexOfFirst { it.endsWith("/action/rest") } &&
				paths.indexOfFirst { it.endsWith("/action/rest") } < paths.indexOfLast { it.endsWith("/equip") },
			"the recovery sits between the refusal and the retry",
		)
		// The retried equip's snapshot is the one the trip ends with: the
		// replaced cap it left in the bag is what gets banked.
		assertEquals("""[{"code":"cap","quantity":1}]""", requests.first { it.first.endsWith("deposit/item") }.second)
		assertEquals("Cloud", after.name)
	}

	@Test
	fun `an equip refused for missing HP twice in a row fails the pass`() = runTest {
		val items = mapOf(
			"wise_hat" to gear("wise_hat", "helmet", effects = listOf(SimpleEffect("wisdom", 3, "Wise."))),
			"cap" to gear("cap", "helmet"),
		)
		val (service, requests) = script(
			stock = mapOf("wise_hat" to 1),
			items = items,
			character = cloud.copy(helmetSlot = "cap", hp = 40, maxHp = 100),
			equipRefusals = 2,
		)

		val failure = assertFailsWith<GameApiException> {
			service.equipWisdomGear(cloud.copy(helmetSlot = "cap"))
		}

		assertEquals(483, failure.statusCode, "the second refusal propagates instead of looping")
		val paths = requests.map { it.first }
		assertEquals(2, paths.count { it.endsWith("/equip") }, "one retry only, never a loop")
		assertEquals(1, paths.count { it.endsWith("/action/rest") }, "one recovery between the two refusals")
		assertTrue(paths.none { it.endsWith("deposit/item") }, "a failed swap banks nothing")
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

	// --- group-fight doctrine (roadmap #4/#9): the tank tanks, the strikers strike ---

	/** The bank's real runes, as the item catalog spells them. */
	private fun runeFixtures() = mapOf(
		"protection_rune" to gear(
			"protection_rune", "rune", level = 20,
			effects = listOf(SimpleEffect("shell", 40, "When below 40% HP, +40% resistance for 3 turns.")),
		),
		"healing_aura_rune" to gear(
			"healing_aura_rune", "rune", level = 20,
			effects = listOf(SimpleEffect("healing_aura", 10, "Every 2 played turns, heals all allies for 10% max HP.")),
		),
		"burn_rune" to gear(
			"burn_rune", "rune", level = 20,
			effects = listOf(SimpleEffect("burn", 20, "On the first turn, applies a burn of 20% of the attack.")),
		),
	)

	/** The fire boss the group fixture fights: only fire ever comes in. */
	private val fireBoss = monster(hp = 500, attackFire = 30)

	@Test
	fun `the group tank wears the protection rune and the defensive kit`() = runTest {
		val items = runeFixtures() + mapOf(
			"bulwark_armor" to gear(
				"bulwark_armor", "body_armor",
				effects = listOf(SimpleEffect("res_fire", 20, "Thick."), SimpleEffect("hp", 30, "Sturdy.")),
			),
			"assault_armor" to gear(
				"assault_armor", "body_armor",
				effects = listOf(SimpleEffect("attack_fire", 60, "Sharp.")),
			),
		)
		val tank = sampleCharacter(name = "Cloud").copy(level = 20, attackFire = 12)
		val (service, requests) = script(
			stock = items.keys.associateWith { 1 },
			items = items,
			character = tank,
			monster = fireBoss,
		)

		service.equipGroupFightGear(tank, "chicken", GroupFightRole.TANK)

		// The tank: shell over burn (defense rune), resistances + HP over raw
		// attack on the armor — the boss only swings fire, so res_fire is the
		// whole defensive value of the piece.
		assertEquals(
			"""[{"code":"protection_rune","slot":"rune"},{"code":"bulwark_armor","slot":"body_armor"}]""",
			requests.single { it.first.endsWith("/equip") }.second,
		)
	}

	@Test
	fun `a group striker wears the attack rune and the attack kit`() = runTest {
		val items = runeFixtures() + mapOf(
			"bulwark_armor" to gear(
				"bulwark_armor", "body_armor",
				effects = listOf(SimpleEffect("res_fire", 20, "Thick."), SimpleEffect("hp", 30, "Sturdy.")),
			),
			"assault_armor" to gear(
				"assault_armor", "body_armor",
				effects = listOf(SimpleEffect("attack_fire", 60, "Sharp.")),
			),
		)
		val striker = sampleCharacter(name = "Kepo").copy(level = 20, attackFire = 12)
		val (service, requests) = script(
			stock = items.keys.associateWith { 1 },
			items = items,
			character = striker,
			monster = fireBoss,
		)

		service.equipGroupFightGear(striker, "chicken", GroupFightRole.STRIKER)

		// The striker: burn over shell (offense rune), the attack armor over
		// the defensive one even though the defensive piece carries combat
		// stats too.
		assertEquals(
			"""[{"code":"burn_rune","slot":"rune"},{"code":"assault_armor","slot":"body_armor"}]""",
			requests.single { it.first.endsWith("/equip") }.second,
		)
	}

	@Test
	fun `the tank keeps its weapon scored for attack`() = runTest {
		val items = runeFixtures() + mapOf(
			"sharp_sword" to gear(
				"sharp_sword", "weapon",
				effects = listOf(SimpleEffect("attack_fire", 30, "Sharp blade.")),
			),
			"heavy_shield" to gear(
				"heavy_shield", "shield",
				effects = listOf(SimpleEffect("res_fire", 20, "Heavy."), SimpleEffect("threat", 12, "Loud.")),
			),
		)
		val tank = sampleCharacter(name = "Cloud").copy(level = 20, attackFire = 12)
		val (service, requests) = script(
			stock = items.keys.associateWith { 1 },
			items = items,
			character = tank,
			monster = fireBoss,
		)

		service.equipGroupFightGear(tank, "chicken", GroupFightRole.TANK)

		// The weapon is the tank's exception: it stays scored for attack
		// (a tank that never swings contributes nothing to the win gate),
		// while the shield goes for resistances and threat.
		assertEquals(
			"""[{"code":"sharp_sword","slot":"weapon"},{"code":"protection_rune","slot":"rune"},{"code":"heavy_shield","slot":"shield"}]""",
			requests.single { it.first.endsWith("/equip") }.second,
		)
	}

	@Test
	fun `a rune above the character's level is never equipped`() = runTest {
		val items = runeFixtures()
		val rookie = sampleCharacter(name = "Cloud").copy(attackFire = 12)
		val (service, requests) = script(
			stock = items.keys.associateWith { 1 },
			items = items,
			character = rookie,
			monster = fireBoss,
		)

		service.equipGroupFightGear(rookie, "chicken", GroupFightRole.TANK)

		assertTrue(
			requests.none { it.first.endsWith("/equip") || it.first.endsWith("withdraw/item") },
			"every banked rune demands level 20; a level-1 character equips none",
		)
	}

	@Test
	fun `the solo passes never touch the rune slot`() = runTest {
		val items = runeFixtures()
		val dressed = sampleCharacter(name = "Cloud").copy(level = 20)
		val (service, requests) = script(
			stock = items.keys.associateWith { 1 },
			items = items,
			character = dressed,
		)

		service.equipWisdomGear(dressed)

		assertTrue(
			requests.none { it.first.endsWith("/equip") || it.first.endsWith("withdraw/item") },
			"a rune is a combat ability, not a gear choice for the wisdom pass",
		)
	}

	@Test
	fun `a withdrawn rune stolen by another character re-decides on the fresh stock`() = runTest {
		val items = runeFixtures()
		val striker = sampleCharacter(name = "Kepo").copy(level = 20, attackFire = 12)
		val (service, requests) = script(
			stock = mapOf("burn_rune" to 1, "healing_aura_rune" to 1),
			items = items,
			character = striker,
			monster = fireBoss,
			stealFirstWithdrawal = true,
		)

		service.equipGroupFightGear(striker, "chicken", GroupFightRole.STRIKER)

		val withdrawals = requests.filter { it.first.endsWith("withdraw/item") }.map { it.second }
		assertEquals(
			listOf(
				"""[{"code":"burn_rune","quantity":1}]""",
				"""[{"code":"healing_aura_rune","quantity":1}]""",
			),
			withdrawals,
			"the attack rune first, then the leftover support rune once the bank ran dry",
		)
		assertEquals(
			"""[{"code":"healing_aura_rune","slot":"rune"}]""",
			requests.single { it.first.endsWith("/equip") }.second,
			"the re-decided rune is what gets worn",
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
