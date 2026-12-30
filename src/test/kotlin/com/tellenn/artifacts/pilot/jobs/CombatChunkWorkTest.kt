package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.GroupUpTarget
import com.tellenn.artifacts.engine.GroupUpBoard
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.RoamingCombatService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The combat chunk lane's boss half (roadmap #4): a queued chunk whose item
 * only boss-type monsters drop is **group content** — never claimed for a
 * solo grind (the roaming lane targets NORMAL/ELITE monsters only), never
 * counted as servable combat work (the fighter's task pass is not held
 * hostage), and routed to the group-up lane instead, with a coverage gate
 * that counts the loot every participant still carries plus the bank before
 * asking for another fight.
 */
class CombatChunkWorkTest {

	private val json = GameApiHttp.DEFAULT_JSON

	/** The wanted material: only King Slime drops it, and King Slime is a boss. */
	private val item = "king_slimeball"

	private val bossTile = GameMap(
		mapId = 7,
		name = "Slime Throne",
		skin = "king_slime",
		x = 1,
		y = 2,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	/** What the shared bank holds of the item. */
	private var bankStock: Map<String, Int> = emptyMap()

	/** What each character still carries of the item — a group fight loots everyone. */
	private var carried: Map<String, Int> = emptyMap()

	/** A non-null stand-in for Mockito's `any()` matcher on a Kotlin non-null parameter. */
	private fun <T> anyValue(): T = any() as T

	/** A non-null stand-in for Mockito's `eq()` matcher on a Kotlin non-null parameter. */
	private fun <T> eqValue(value: T): T = eq(value) as T

	/** A crew member on the boss tile, carrying whatever [carried] says. */
	private fun member(name: String): Character {
		val units = carried[name] ?: 0
		return sampleCharacter(name = name, x = 1, y = 2, mapId = 7).copy(
			attackAir = 50,
			inventory = if (units > 0) listOf(InventorySlot(slot = 0, code = item, quantity = units)) else emptyList(),
		)
	}

	/** King Slime — the level-1 crew can beat it, so the group-up gate opens. */
	private fun kingSlime() = Monster(
		name = "King Slime",
		code = "king_slime",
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
		drops = listOf(DropRate(code = item, rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	/** A NORMAL dropper of [code] — the solo roam target shape. */
	private fun normalMonster(code: String) = Monster(
		name = "Dropper of $code",
		code = "dropper_$code",
		level = 1,
		type = MonsterType.NORMAL,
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
		drops = listOf(DropRate(code = code, rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	/** One scripted combat-chunk lane plus its collaborators, ready to assert on. */
	private class Lane(
		val lane: CombatChunkWork,
		val pool: WorkPool,
		val groupUps: GroupUpBoard,
		val interrupts: InterruptFlag,
		val groupUp: GroupUpService,
		val roaming: RoamingCombatService,
	)

	/**
	 * The scripted world: the wanted item is boss-only (King Slime), anything
	 * else has a NORMAL dropper, no resource drops anything, and the bank and
	 * the crew's bags answer [bankStock] and [carried]. [mockedGroupUp]
	 * replaces the real group-up when the verdict must be forced.
	 */
	private fun script(mockedGroupUp: GroupUpService? = null): Lane {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when {
				path == "my/characters" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(ListSerializer(Character.serializer())),
						GameEnvelope(CharacterRoster.all.map { member(it.name) }),
					),
				)

				path.startsWith("characters/") -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(member(path.removePrefix("characters/"))),
					),
				)

				path == "resources" -> respond(
					json.encodeToString(
						DataPage.serializer(Resource.serializer()),
						DataPage(data = emptyList(), total = 0, page = 1, size = 1, pages = 0),
					),
				)

				path == "monsters" -> {
					val drop = request.url.parameters["drop"]
					val data = when (drop) {
						item -> listOf(kingSlime())
						null -> emptyList()
						else -> listOf(normalMonster(drop))
					}
					respond(
						json.encodeToString(
							DataPage.serializer(Monster.serializer()),
							DataPage(data = data, total = data.size, page = 1, size = 100, pages = if (data.isEmpty()) 0 else 1),
						),
					)
				}

				path == "maps" -> respond(
					json.encodeToString(
						DataPage.serializer(GameMap.serializer()),
						DataPage(data = listOf(bossTile), total = 1, page = 1, size = 100, pages = 1),
					),
				)

				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(
							data = bankStock.map { (code, quantity) -> SimpleItem(code, quantity) },
							total = bankStock.size,
							page = 1,
							size = 100,
							pages = if (bankStock.isEmpty()) 0 else 1,
						),
					),
				)

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		val movement = MovementService(gameApi, emptyWorld())
		val pool = WorkPool()
		val groupUps = GroupUpBoard()
		val interrupts = InterruptFlag()
		val groupUp = mockedGroupUp ?: GroupUpService(
			gameApi,
			movement,
			TaskGearService(gameApi, movement, BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)),
			pool,
			groupUps,
			interrupts,
		)
		val roaming = mock(RoamingCombatService::class.java)
		return Lane(
			CombatChunkWork(
				pool,
				groupUps,
				MaterialCostEstimator(gameApi),
				roaming,
				groupUp,
				gameApi,
				BankService(gameApi, PassthroughBankState(gameApi)),
			),
			pool,
			groupUps,
			interrupts,
			groupUp,
			roaming,
		)
	}

	@Test
	fun `a boss-only chunk is never ground solo - the crew is called for the boss instead`() = runTest {
		val lane = script()
		lane.pool.queueWork(requester = "Renoir", itemCode = item, quantity = 6)

		val outcome = lane.lane.serve(member("Cloud"))

		assertEquals(CombatChunkWork.Outcome.NONE, outcome, "no solo chunk was claimed")
		val call = lane.groupUps.groupUpCall()!!
		assertEquals("king_slime", call.bossCode)
		assertEquals("Cloud", call.leader, "the fighter leads")
		assertEquals(listOf("Cloud", "Renoir", "Kepo"), call.participants)
		assertEquals("Cloud", call.requestedBy, "the pass that spotted the stuck need asks")
		listOf("Cloud", "Renoir", "Kepo").forEach { name ->
			assertEquals(InterruptReason.GROUP_UP, lane.interrupts.reasonOf(name), "$name must be interrupted")
		}
		verify(lane.roaming, never()).grind(anyValue(), anyString(), anyInt(), anyValue())
		val chunk = lane.pool.queue().single()
		assertEquals(ChunkState.OPEN, chunk.state, "the chunk waits for the trio's banked loot")
		assertNull(chunk.claimedBy)
	}

	@Test
	fun `no second call while the crew's bank and carried loot cover the need`() = runTest {
		bankStock = mapOf(item to 2)
		carried = mapOf("Cloud" to 1, "Renoir" to 1, "Kepo" to 2) // the previous fight's loot, still in the three bags
		val lane = script()
		lane.pool.queueWork(requester = "Renoir", itemCode = item, quantity = 6)

		lane.lane.serve(member("Cloud"))

		assertNull(lane.groupUps.groupUpCall(), "2 banked + 4 carried already cover the 6-unit need")
		verify(lane.roaming, never()).grind(anyValue(), anyString(), anyInt(), anyValue())
		assertEquals(ChunkState.OPEN, lane.pool.queue().single().state)
	}

	@Test
	fun `a refused group-up backs the item off and is retried after the backoff`() = runTest {
		val groupUp = mock(GroupUpService::class.java)
		doReturn(false).`when`(groupUp).requestBossFor(anyValue(), anyValue())
		val lane = script(mockedGroupUp = groupUp)
		lane.pool.queueWork(requester = "Renoir", itemCode = item, quantity = 6)
		var now = Instant.parse("2026-12-28T12:00:00Z")
		lane.lane.clock = Clock.fixed(now, ZoneOffset.UTC)

		lane.lane.serve(member("Cloud"))
		lane.lane.serve(member("Cloud"))

		verify(lane.groupUp, times(1)).requestBossFor(eqValue(item), anyValue())
		assertFalse(lane.lane.canServe("Cloud"), "group content is not solo work either")

		now = now.plus(CombatChunkWork.RETRY_AFTER).plusSeconds(1)
		lane.lane.clock = Clock.fixed(now, ZoneOffset.UTC)
		lane.lane.serve(member("Cloud"))

		verify(lane.groupUp, times(2)).requestBossFor(eqValue(item), anyValue())
	}

	@Test
	fun `canServe counts a normal monster drop but never group content`() = runTest {
		val lane = script()
		lane.pool.queueWork(requester = "Renoir", itemCode = item, quantity = 6)
		assertFalse(lane.lane.canServe("Cloud"), "a boss-only chunk is the trio's work, not a solo grind")

		lane.pool.queueWork(requester = "Renoir", itemCode = "chicken_wing", quantity = 4)
		assertTrue(lane.lane.canServe("Cloud"), "a normal monster drop stays solo combat work")
	}

	@Test
	fun `a live call suppresses the ask, and a finished fight may ask again`() = runTest {
		val groupUp = mock(GroupUpService::class.java)
		doReturn(true).`when`(groupUp).requestBossFor(anyValue(), anyValue())
		val lane = script(mockedGroupUp = groupUp)
		lane.pool.queueWork(requester = "Renoir", itemCode = item, quantity = 6)

		lane.lane.serve(member("Cloud")) // the ask succeeded: no backoff
		lane.groupUps.requestGroupUp(
			bossCode = "king_slime",
			target = GroupUpTarget(mapId = 7, x = 1, y = 2),
			leader = "Cloud",
			participants = listOf("Cloud", "Renoir", "Kepo"),
			requester = "Cloud",
		)
		lane.lane.serve(member("Cloud")) // a live call: no ask at all

		verify(lane.groupUp, times(1)).requestBossFor(eqValue(item), anyValue())

		lane.groupUps.finishGroupUp()
		lane.lane.serve(member("Cloud")) // the fight is over, the need still stands: ask again

		verify(lane.groupUp, times(2)).requestBossFor(eqValue(item), anyValue())
	}
}
