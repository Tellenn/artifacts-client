package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.model.action.RestActionData
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.combat.CharacterFight
import com.tellenn.artifacts.api.model.combat.CharacterMultiFightResult
import com.tellenn.artifacts.api.model.combat.FightActionData
import com.tellenn.artifacts.api.model.combat.FightResult
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.raid.Raid
import com.tellenn.artifacts.api.model.raid.RaidSchedule
import com.tellenn.artifacts.api.model.raid.RaidStatus
import com.tellenn.artifacts.api.model.raid.RaidWeekday
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.action.EquipActionData
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.services.CombatService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.simulation.EquippedPotion
import com.tellenn.artifacts.simulation.PotionEffect
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaidServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val raidTile = GameMap(
		mapId = 7,
		name = "Raid Lair",
		skin = "raid_x",
		x = 1,
		y = 2,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private val bankTile = GameMap(
		mapId = 271,
		name = "Bank",
		skin = "bank",
		x = 4,
		y = 5,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	/** Flips once the first raid fight happened: post-fight snapshots come back wounded. */
	private var wounded = false

	private fun characterAt(name: String, hp: Int) =
		sampleCharacter(name = name, x = 1, y = 2, mapId = 7).copy(hp = hp, maxHp = 100, attackAir = 50)

	private fun atBank(name: String) = sampleCharacter(name = name, x = 4, y = 5, mapId = 271)

	/** What `characters/{name}` answers: the live (possibly wounded) snapshot. */
	private fun live(name: String) = characterAt(name, if (wounded) 40 else 100)

	private fun <T> envelope(serializer: KSerializer<T>, value: T): String =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private fun script(): Triple<RaidService, InterruptFlag, MutableList<Pair<String, String?>>> {
		val requests = mutableListOf<Pair<String, String?>>()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path == "maps" -> {
					val tile = if (request.url.parameters["content_type"] == "bank") bankTile else raidTile
					respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = listOf(tile), total = 1, page = 1, size = 100, pages = 1),
						),
					)
				}

				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(data = emptyList(), total = 0, page = 1, size = 100, pages = 1),
					),
				)

				path == "monsters/raid_boss" -> respond(envelope(Monster.serializer(), boss()))

			path == "my/Cloud/action/bank/withdraw/item" -> respond(
					envelope(
						BankItemActionData.serializer(),
						BankItemActionData(
							cooldown = cooldown(),
							items = listOf(SimpleItem("health_potion", 5)),
							bank = emptyList(),
							character = atBank("Cloud").copy(
								inventory = listOf(InventorySlot(0, "health_potion", 5)),
							),
						),
					),
				)

				path == "my/Cloud/action/equip" -> respond(
					envelope(
						EquipActionData.serializer(),
						EquipActionData(
							cooldown = cooldown(),
							items = emptyList(),
							character = atBank("Cloud").copy(
								utility1Slot = "health_potion",
								utility1SlotQuantity = 5,
							),
						),
					),
				)

				path == "my/Cloud/action/fight" -> {
					wounded = true
					respond(
						envelope(
							FightActionData.serializer(),
							FightActionData(
								cooldown = cooldown(),
								fight = CharacterFight(
									result = FightResult.WIN,
									turns = 2,
									opponent = "raid_boss",
									logs = emptyList(),
									characters = listOf(
										CharacterMultiFightResult("Cloud", xp = 10, gold = 5, drops = emptyList(), finalHp = 80),
									),
								),
								characters = listOf(
									characterAt("Cloud", 80),
									characterAt("Renoir", 80),
									characterAt("Kepo", 80),
								),
							),
						),
					)
				}

				path.startsWith("my/") && path.endsWith("/action/rest") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/rest")
					respond(
						envelope(
							RestActionData.serializer(),
							RestActionData(cooldown = cooldown(), hpRestored = 100, character = characterAt(name, 100)),
						),
					)
				}

				path.startsWith("characters/") -> respond(
					envelope(Character.serializer(), live(path.removePrefix("characters/"))),
				)

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val movement = MovementService(gameApi, emptyWorld())
		val interrupts = InterruptFlag()
		val service = RaidService(
			gameApi,
			movement,
			TaskGearService(gameApi, movement, BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)),
			CombatService(gameApi, movement),
			BankService(gameApi, PassthroughBankState(gameApi)),
			EquipmentService(gameApi),
			interrupts,
		)
		return Triple(service, interrupts, requests)
	}

	private fun raid() = Raid(
		code = "test_raid",
		name = "Test Raid",
		description = null,
		monster = "raid_boss",
		schedule = RaidSchedule(
			weekdays = listOf(RaidWeekday.MONDAY),
			startHourUtc = 21,
			startMinuteUtc = 0,
			durationHours = 12,
		),
		rewards = null,
		status = RaidStatus.UPCOMING,
		nextStartAt = "2026-12-14T21:00:00Z",
	)

	private fun boss(attack: Int = 0, hp: Int = 10_000) = Monster(
		name = "Raid Boss",
		code = "raid_boss",
		level = 10,
		type = MonsterType.RAID_BOSS,
		hp = hp,
		attackFire = attack,
		attackEarth = attack,
		attackWater = attack,
		attackAir = attack,
		resFire = 0,
		resEarth = 0,
		resWater = 0,
		resAir = 0,
		criticalStrike = 0,
		initiative = 0,
		effects = emptyList(),
		minGold = 0,
		maxGold = 0,
		drops = emptyList(),
	)

	private fun team() = listOf(characterAt("Cloud", 100), characterAt("Renoir", 100), characterAt("Kepo", 100))

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-07T00:00:00Z",
		expiration = "2026-12-07T00:00:01Z",
	)

	@Test
	fun `the gate opens five minutes before the opening and closes at it`() {
		val (service, _, _) = script()
		val start = Instant.parse("2026-12-14T21:00:00Z")

		assertEquals(start.minusSeconds(300), service.gateInstant(raid(), start.minusSeconds(3600)))
		assertEquals(
			start.minusSeconds(120),
			service.gateInstant(raid(), start.minusSeconds(120)),
			"inside the window, the gate is now",
		)
		assertNull(service.gateInstant(raid(), start.plusSeconds(1)), "after the opening, the catalog moves on")
	}

	@Test
	fun `the raid gate demands 100 percent survival`() = runTest {
		val (service, _, _) = script()

		val safe = assertNotNull(
			service.raidPotions(raid(), boss(attack = 0, hp = 1_000_000), team()),
			"an attackless, unkillable boss cannot kill anyone: survival is total even with zero wins",
		)
		assertTrue(safe.isEmpty(), "no potions are needed when nobody can die")
		assertNull(
			service.raidPotions(raid(), boss(attack = 9999), team()),
			"one death is enough to skip the raid",
		)
	}

	@Test
	fun `the gate's potion plan is withdrawn and equipped into the utility slots`() = runTest {
		val (service, _, requests) = script()
		val potion = EquippedPotion(
			name = "Health Potion",
			code = "health_potion",
			effects = listOf(PotionEffect.Restore(100)),
			quantity = 5,
		)

		service.equipRaidPotions(atBank("Cloud"), listOf(potion))

		assertEquals(
			"""[{"code":"health_potion","quantity":5}]""",
			requests.single { it.first == "my/Cloud/action/bank/withdraw/item" }.second,
		)
		assertEquals(
			"""[{"code":"health_potion","slot":"utility1","quantity":5}]""",
			requests.single { it.first == "my/Cloud/action/equip" }.second,
		)
	}

	@Test
	fun `arming a raid flags the trio and resolves the raid map`() = runTest {
		val (service, interrupts, requests) = script()

		val plan = assertNotNull(service.arm(raid(), boss(), team()))

		assertEquals(raidTile, plan.target)
		assertEquals("Cloud", plan.leader, "the fighter leads")
		assertEquals(listOf("Cloud", "Renoir", "Kepo"), plan.participants)
		assertEquals(RaidPhase.PREPARING, plan.phase)
		plan.participants.forEach { name ->
			assertEquals(InterruptReason.RAID, interrupts.reasonOf(name), "$name must be interrupted")
		}
		assertTrue(requests.any { it.first == "maps" }, "the raid map is looked up once")
	}

	@Test
	fun `the trio prepares, fights, rests, then fights again`() = runTest {
		val (service, _, requests) = script()
		val plan = assertNotNull(service.arm(raid(), boss(), team()))

		assertTrue(service.step("Cloud"))
		assertTrue(service.step("Renoir"))
		assertTrue(service.step("Kepo"))
		assertEquals(RaidPhase.FIGHTING, plan.phase, "all three ready → fighting")

		assertTrue(service.step("Cloud"))
		assertEquals(1, plan.fights)
		assertEquals(RaidPhase.RESTING, plan.phase, "a fight is always followed by rest")
		assertEquals(
			"""{"participants":["Renoir","Kepo"]}""",
			requests.single { it.first == "my/Cloud/action/fight" }.second,
		)

		assertTrue(service.step("Cloud"))
		assertTrue(service.step("Renoir"))
		assertTrue(service.step("Kepo"))
		assertEquals(RaidPhase.FIGHTING, plan.phase, "everyone rested → fighting again")
		assertEquals(3, requests.count { it.first.endsWith("/action/rest") })

		assertTrue(service.step("Cloud"))
		assertEquals(2, plan.fights)
	}

	@Test
	fun `a character outside the trio never gets a raid step`() = runTest {
		val (service, _, _) = script()
		service.arm(raid(), boss(), team())

		assertFalse(service.step("Tellenn"))
	}
}
