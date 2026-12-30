package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.model.action.MoveActionData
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
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.GroupUpState
import com.tellenn.artifacts.engine.GroupUpTarget
import com.tellenn.artifacts.engine.GroupUpBoard
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.crew.GroupFightRole
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupUpServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val bossTile = GameMap(
		mapId = 7,
		name = "Boss Lair",
		skin = "boss_x",
		x = 1,
		y = 2,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	/** Everyone already stands on the boss tile; the bank is empty. */
	private fun onTile(name: String) = sampleCharacter(name = name, x = 1, y = 2, mapId = 7).copy(attackAir = 50)

	private fun <T> envelope(serializer: kotlinx.serialization.KSerializer<T>, value: T): String =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private lateinit var interrupts: InterruptFlag
	private lateinit var groupUps: GroupUpBoard

	/** The group-fight role each participant was dressed for (strandAtBank mock). */
	private val dressedAs = mutableMapOf<String, GroupFightRole>()

	/** A non-null stand-in for Mockito's `any()` matcher on a Kotlin non-null parameter. */
	private fun <T> anyValue(): T = any() as T

	/** Where a bank-tripping equip leaves a participant: the bank map, off the boss tile. */
	private fun atBank(name: String) = sampleCharacter(name = name, x = 4, y = 5, mapId = 271)

	/**
	 * The scripted crew rendezvous. [strandAtBank] replaces the real gearing
	 * with a mock that parks every participant at the bank — the 2026-12-08
	 * scenario — and makes the live snapshots follow, so the leader's
	 * verification sees the truth (bugs.md). The mock also records the
	 * group-fight role each participant was dressed for.
	 */
	private suspend fun script(strandAtBank: Boolean = false): Triple<GroupUpService, WorkPool, MutableList<Pair<String, String?>>> {
		val requests = mutableListOf<Pair<String, String?>>()
		val parkedAtBank = mutableSetOf<String>()
		dressedAs.clear()
		val gear = if (strandAtBank) mock(TaskGearService::class.java).also { mocked ->
			doAnswer { invocation ->
				val character = invocation.getArgument<Character>(0)
				dressedAs[character.name] = invocation.getArgument(2)
				parkedAtBank += character.name
				atBank(character.name)
			}.`when`(mocked).equipGroupFightGear(anyValue(), anyString(), anyValue())
		} else {
			null
		}
		val live: (String) -> Character = { name -> if (name in parkedAtBank) atBank(name) else onTile(name) }
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when {
				path == "my/characters" -> respond(
					envelope(ListSerializer(Character.serializer()), CharacterRoster.all.map { live(it.name) }),
				)

				path.startsWith("characters/") -> respond(
					envelope(Character.serializer(), live(path.removePrefix("characters/"))),
				)

				path == "maps/id/7" -> respond(envelope(GameMap.serializer(), bossTile))

				path == "maps" -> respond(
					json.encodeToString(
						DataPage.serializer(GameMap.serializer()),
						DataPage(data = listOf(bossTile), total = 1, page = 1, size = 100, pages = 1),
					),
				)

				path.startsWith("monsters/") -> {
					val code = path.removePrefix("monsters/")
					val target = boss().let { if (code == it.code) it else it.copy(code = code, type = MonsterType.NORMAL) }
					respond(envelope(Monster.serializer(), target))
				}

				path == "monsters" -> {
					val drop = request.url.parameters["drop"]
					val matching = listOf(boss()).filter { m -> drop == null || m.drops.any { it.code == drop } }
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
						DataPage(data = emptyList(), total = 0, page = 1, size = 100, pages = 1),
					),
				)

				path == "my/Cloud/action/fight" -> respond(
					envelope(
						FightActionData.serializer(),
						FightActionData(
							cooldown = cooldown(),
							fight = CharacterFight(
								result = FightResult.WIN,
								turns = 2,
								opponent = "boss_x",
								logs = emptyList(),
								characters = listOf(
									CharacterMultiFightResult("Cloud", xp = 10, gold = 5, drops = emptyList(), finalHp = 80),
								),
							),
							characters = listOf(onTile("Cloud"), onTile("Renoir"), onTile("Kepo")),
						),
					),
				)

				path.startsWith("my/") && path.endsWith("/action/move") -> {
					val name = path.removePrefix("my/").removeSuffix("/action/move")
					parkedAtBank -= name
					respond(
						envelope(
							MoveActionData.serializer(),
							MoveActionData(
								cooldown = cooldown(),
								destination = bossTile,
								path = emptyList(),
								character = onTile(name),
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
		val pool = WorkPool()
		val groupUps = GroupUpBoard()
		interrupts = InterruptFlag()
		this.groupUps = groupUps
		val service = GroupUpService(
			gameApi,
			movement,
			gear ?: TaskGearService(gameApi, movement, BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)),
			pool,
			groupUps,
			interrupts,
		)
		return Triple(service, pool, requests)
	}

	/** A boss the level-1 crew can actually beat, dropping the wanted sword. */
	private fun boss() = Monster(
		name = "Boss X",
		code = "boss_x",
		level = 1,
		type = MonsterType.BOSS,
		hp = 10,
		attackFire = 0,
		attackEarth = 0,
		attackWater = 0,
		attackAir = 0,
		resFire = 0,
		resEarth = 0,
		resWater = 0,
		resAir = 0,
		criticalStrike = 0,
		initiative = 0,
		effects = emptyList(),
		minGold = 0,
		maxGold = 0,
		drops = listOf(DropRate(code = "copper_sword", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private fun GroupUpBoard.call() = requestGroupUp(
		bossCode = "boss_x",
		target = GroupUpTarget(mapId = 7, x = 1, y = 2),
		leader = "Cloud",
		participants = listOf("Cloud", "Renoir", "Kepo"),
		requester = "Renoir",
	)

	@Test
	fun `participants travel, equip and mark ready, then the leader fights with them`() = runTest {
		val (groupUp, pool, requests) = script()
		groupUps.call()

		assertTrue(groupUp.step("Renoir"))
		assertTrue(groupUp.step("Kepo"))
		assertEquals(GroupUpState.REQUESTED, groupUps.groupUpCall()?.state, "the leader is not ready yet")

		assertTrue(groupUp.step("Cloud"))
		assertEquals(GroupUpState.READY, groupUps.groupUpCall()?.state)

		assertTrue(groupUp.step("Cloud"))

		val fight = requests.single { it.first == "my/Cloud/action/fight" }
		assertEquals("""{"participants":["Renoir","Kepo"]}""", fight.second)
		assertNull(groupUps.groupUpCall(), "the call clears after the fight")
	}

	@Test
	fun `a participant left at the bank by gearing travels back before ready`() = runTest {
		val (groupUp, pool, requests) = script(strandAtBank = true)
		groupUps.call()

		assertTrue(groupUp.step("Renoir"))
		val call = groupUps.groupUpCall()!!
		assertTrue("Renoir" in call.ready, "ready is marked once actually back on the tile")
		assertTrue(
			requests.any { it.first == "my/Renoir/action/move" },
			"the gear trip's return leg happened before ready",
		)

		// The rendezvous completes: the leader is not left waiting on a
		// participant the bank stranded (the call used to expire instead).
		groupUp.step("Kepo")
		groupUp.step("Cloud")
		assertEquals(GroupUpState.READY, groupUps.groupUpCall()?.state)
		groupUp.step("Cloud")

		requests.single { it.first == "my/Cloud/action/fight" }
		assertNull(groupUps.groupUpCall(), "the call clears after the fight")
	}

	@Test
	fun `the rendezvous dresses the leader as tank and the helpers as strikers`() = runTest {
		val (groupUp, pool, _) = script(strandAtBank = true)
		groupUps.call()

		groupUp.step("Renoir")
		groupUp.step("Kepo")
		groupUp.step("Cloud")

		assertEquals(GroupFightRole.TANK, dressedAs["Cloud"], "the fighter leads and takes the hits")
		assertEquals(GroupFightRole.STRIKER, dressedAs["Renoir"])
		assertEquals(GroupFightRole.STRIKER, dressedAs["Kepo"])
	}

	@Test
	fun `no call, no group-up step`() = runTest {
		val (groupUp, _, _) = script()

		assertFalse(groupUp.step("Renoir"))
	}

	@Test
	fun `the first group-up step releases the work-chunk lock the pass held`() = runTest {
		val (groupUp, pool, _) = script()
		pool.queueWork("Cloud", "copper", 40)
		pool.claim("Renoir")
		groupUps.call()

		groupUp.step("Renoir")

		val open = pool.queue().single()
		assertEquals(ChunkState.OPEN, open.state, "no ghost lock while the crew is on the boss")
		assertNull(open.claimedBy)
	}

	@Test
	fun `the crafter's trigger posts the nearest winnable boss and flags the crew`() = runTest {
		val (groupUp, pool, _) = script()

		assertTrue(groupUp.requestBossFor("copper_sword", onTile("Renoir")))

		val call = groupUps.groupUpCall()!!
		assertEquals("boss_x", call.bossCode)
		assertEquals(GroupUpTarget(mapId = 7, x = 1, y = 2), call.target)
		assertEquals("Cloud", call.leader, "the fighter leads")
		assertEquals(listOf("Cloud", "Renoir", "Kepo"), call.participants)
		assertEquals("Renoir", call.requestedBy)
		listOf("Cloud", "Renoir", "Kepo").forEach { name ->
			assertEquals(InterruptReason.GROUP_UP, interrupts.reasonOf(name), "$name must be interrupted")
		}
	}

	@Test
	fun `no boss drops the item, no call`() = runTest {
		val (groupUp, pool, _) = script()

		assertFalse(groupUp.requestBossFor("unknown_item", onTile("Renoir")))

		assertNull(groupUps.groupUpCall())
	}

	@Test
	fun `a manual boss order posts the call for that boss and flags the crew`() = runTest {
		val (groupUp, pool, _) = script()

		assertTrue(groupUp.requestBoss("boss_x", onTile("Cloud")))

		val call = groupUps.groupUpCall()!!
		assertEquals("boss_x", call.bossCode)
		assertEquals("Cloud", call.leader)
		assertEquals("Cloud", call.requestedBy, "the ordering character requests it")
		listOf("Cloud", "Renoir", "Kepo").forEach { name ->
			assertEquals(InterruptReason.GROUP_UP, interrupts.reasonOf(name), "$name must be interrupted")
		}
	}

	@Test
	fun `a manual boss order for a non-boss is refused`() = runTest {
		val (groupUp, pool, _) = script()

		assertFailsWith<IllegalStateException> { groupUp.requestBoss("chicken", onTile("Cloud")) }

		assertNull(groupUps.groupUpCall())
	}

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-07T00:00:00Z",
		expiration = "2026-12-07T00:00:01Z",
	)
}
