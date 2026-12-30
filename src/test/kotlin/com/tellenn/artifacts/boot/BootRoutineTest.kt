package com.tellenn.artifacts.boot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.account.RateLimitScope
import com.tellenn.artifacts.api.model.account.RateLimitsData
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.npc.NPC
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.status.ServerStatus
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.pilot.CharacterInitializer
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.pilot.RaidService
import com.tellenn.artifacts.pilot.jobs.JobInitializer
import com.tellenn.artifacts.realtime.WorldListener
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import com.tellenn.artifacts.world.WorldGraph
import com.tellenn.artifacts.world.WorldGraphProvider
import com.tellenn.artifacts.engine.CharacterManager
import com.tellenn.artifacts.engine.JobEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BootRoutineTest {

	private val json = GameApiHttp.DEFAULT_JSON

	/** The one bank tile every character is parked on — no move, nothing to deposit. */
	private val bank = GameMap(
		mapId = 271,
		name = "Bank",
		skin = "bank",
		x = 4,
		y = 5,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private val rosterNames = CharacterRoster.all.map { it.name }

	private fun parked(name: String) = sampleCharacter(name = name, x = 4, y = 5, mapId = 271)

	/**
	 * A [GameApi] whose transport answers the whole boot call chain, capturing
	 * request paths. With [rejectFirstRates] the first token validation gets a
	 * 401 — the routine must retry it, not die.
	 */
	private fun gameApi(rejectFirstRates: Boolean = false): Pair<GameApi, MutableList<String>> {
		val requests = mutableListOf<String>()
		var ratesCalls = 0
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path
			when {
				path == "" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(ServerStatus.serializer()),
						GameEnvelope(
							ServerStatus(
								version = "9.0.0",
								serverTime = "2026-12-09T00:00:00.000Z",
								maxLevel = 50,
								maxSkillLevel = 50,
								charactersOnline = 1,
								rateLimits = emptyList(),
							),
						),
					),
				)

				path == "my/rates" -> {
					ratesCalls++
					if (rejectFirstRates && ratesCalls == 1) {
						respond("""{"error":{"code":498,"message":"Token is invalid."}}""", HttpStatusCode.Unauthorized)
					} else {
						respond(
							json.encodeToString(
								GameEnvelope.serializer(RateLimitsData.serializer()),
								GameEnvelope(
									RateLimitsData(
										account = RateLimitScope(),
										data = RateLimitScope(),
										action = RateLimitScope(),
										simulation = RateLimitScope(),
									),
								),
							),
						)
					}
				}

				path == "my/characters" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(ListSerializer(Character.serializer())),
						GameEnvelope(rosterNames.map { parked(it) }),
					),
				)

				path == "npcs/items" -> respond(
					json.encodeToString(DataPage.serializer(NPCItem.serializer()), DataPage(emptyList(), 0, 1, 100, 0)),
				)

				path == "items" || path == "monsters" || path == "resources" || path == "npcs/details" -> respond(
					when (path) {
						"items" -> json.encodeToString(DataPage.serializer(Item.serializer()), DataPage(emptyList(), 0, 1, 100, 0))
						"monsters" -> json.encodeToString(DataPage.serializer(Monster.serializer()), DataPage(emptyList(), 0, 1, 100, 0))
						"resources" -> json.encodeToString(DataPage.serializer(Resource.serializer()), DataPage(emptyList(), 0, 1, 100, 0))
						else -> json.encodeToString(DataPage.serializer(NPC.serializer()), DataPage(emptyList(), 0, 1, 100, 0))
					},
				)

				path == "maps" -> respond(
					json.encodeToString(
						DataPage.serializer(GameMap.serializer()),
						DataPage(data = listOf(bank), total = 1, page = 1, size = 100, pages = 1),
					),
				)

				path.startsWith("characters/") -> {
					val name = path.removePrefix("characters/")
					if (name in rosterNames) {
					 respond(
							json.encodeToString(
								GameEnvelope.serializer(Character.serializer()),
								GameEnvelope(parked(name)),
							),
						)
					} else {
						error("unexpected path: $path")
					}
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		return GameApi(GameApiConfig(), http) to requests
	}

	/** Catalog fake: records the boot-synced snapshot. */
	private class FakeCatalog : CatalogCache {
		var syncedItems: List<Item> = emptyList()
		var syncedMonsters: List<Monster> = emptyList()
		var syncedResources: List<Resource> = emptyList()
		var syncedNpcs: List<NPC> = emptyList()
		var syncedNpcItems: List<NPCItem> = emptyList()
		override suspend fun items(): List<Item> = syncedItems
		override suspend fun monsters(): List<Monster> = syncedMonsters
		override suspend fun resources(): List<Resource> = syncedResources
		override suspend fun npcs(): List<NPC> = syncedNpcs
		override suspend fun npcItems(): List<NPCItem> = syncedNpcItems
		override suspend fun putItem(item: Item) = Unit
		override suspend fun putMonster(monster: Monster) = Unit
		override suspend fun putResource(resource: Resource) = Unit
		override suspend fun putNpc(npc: NPC) = Unit
		override suspend fun replace(
			items: List<Item>,
			monsters: List<Monster>,
			resources: List<Resource>,
			npcs: List<NPC>,
			npcItems: List<NPCItem>,
		) {
			syncedItems = items
			syncedMonsters = monsters
			syncedResources = resources
			syncedNpcs = npcs
			syncedNpcItems = npcItems
		}
	}

	/** World-sync fake: counts refreshes, optionally failing the first one. */
	private class FakeWorld(private val failFirstRefresh: Boolean) : WorldGraphProvider {
		var refreshes = 0
		override suspend fun world(): WorldGraph = WorldGraph(emptyList(), emptyMap())
		override suspend fun refresh(): WorldGraph {
			refreshes++
			if (failFirstRefresh && refreshes == 1) throw IllegalStateException("game unreachable")
			return WorldGraph(emptyList(), emptyMap())
		}

		override suspend fun upsertAll(maps: Collection<GameMap>): WorldGraph = WorldGraph(emptyList(), emptyMap())
	}

	private fun routine(
		gameApi: GameApi,
		world: FakeWorld,
		listener: WorldListener = mock(WorldListener::class.java),
		raids: RaidService = mock(RaidService::class.java),
		catalog: FakeCatalog = FakeCatalog(),
	) = BootRoutine(
		gameApi,
		world,
		catalog,
		CharacterInitializer(gameApi),
		JobInitializer(gameApi, MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi)), EquipmentService(gameApi)),
		// No jobs: every roster character logs idle, so the boot script stays
		// deterministic (loop behavior has its own JobEngineTest).
		JobEngine(CharacterManager(), jobs = emptyList()),
		raids,
		listener,
	)

	@Test
	fun `boot validates the token, syncs the world, ensures the roster and normalizes everyone`() = runTest {
		val (gameApi, requests) = gameApi()
		val world = FakeWorld(failFirstRefresh = false)
		val listener = mock(WorldListener::class.java)
		val raids = mock(RaidService::class.java)

		routine(gameApi, world, listener, raids).awaitBoot()

		verify(listener).start()
		verify(raids).start()
		assertEquals(1, world.refreshes, "the world graph must be synced exactly once")
		assertEquals("", requests.first(), "the clock alignment read must be the first call")
		assertEquals("my/rates", requests[1], "token validation must follow it")
		assertEquals("items", requests[2], "the item catalog sync comes before character work")
		assertEquals("monsters", requests[3], "the monster catalog sync follows items")
		assertEquals("resources", requests[4], "the resource catalog sync follows monsters")
		assertEquals("npcs/details", requests[5], "the NPC catalog sync follows resources")
		assertEquals("npcs/items", requests[6], "the NPC item listings sync follows the NPC catalog")
		assertEquals("my/characters", requests[7], "the roster check must precede any character work")
		assertEquals(1, requests.count { it == "my/rates" })
		rosterNames.forEach { name ->
			assertEquals(
				1,
				requests.count { it == "characters/$name" },
				"$name must be fetched once to start its normalization; the deposit responses carry the result",
			)
		}
		assertEquals(5, requests.count { it == "maps" }, "one nearest-bank lookup per character")
		assertTrue(
			requests.none { it.contains("/action/") },
			"characters parked at the bank with empty pockets must neither move nor deposit",
		)
	}

	@Test
	fun `a failed pass retries the whole sequence after the retry delay`() = runTest {
		val (gameApi, requests) = gameApi()
		val world = FakeWorld(failFirstRefresh = true)

		// The default 10-minute retry delay is virtual time under runTest: skipped, still exercised.
		routine(gameApi, world).awaitBoot()

		assertEquals(2, world.refreshes, "the world sync must be retried after failing once")
		assertEquals(2, requests.count { it == "my/rates" }, "a retry re-runs the whole sequence, token validation included")
	}

	@Test
	fun `a listener start failure does not fail or retry boot`() = runTest {
		val (gameApi, requests) = gameApi()
		val world = FakeWorld(failFirstRefresh = false)
		val listener = mock(WorldListener::class.java)
		doThrow(IllegalStateException("websocket unavailable")).`when`(listener).start()

		routine(gameApi, world, listener).awaitBoot()

		verify(listener).start()
		assertEquals(1, world.refreshes)
		assertEquals(1, requests.count { it == "my/rates" }, "boot must not retry because the listener failed")
	}

	@Test
	fun `a rejected token is retried, not fatal`() = runTest {
		val (gameApi, requests) = gameApi(rejectFirstRates = true)
		val world = FakeWorld(failFirstRefresh = false)

		routine(gameApi, world).awaitBoot()

		assertEquals(2, requests.count { it == "my/rates" }, "the token validation must be attempted again")
		assertEquals(1, world.refreshes, "only the successful pass reaches the world sync")
	}
}
