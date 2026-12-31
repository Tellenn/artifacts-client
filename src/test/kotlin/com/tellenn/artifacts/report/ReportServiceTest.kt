package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.ApiErrorReport
import com.tellenn.artifacts.api.CharacterSnapshots
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.RateLimitTracker
import com.tellenn.artifacts.api.ServerClock
import com.tellenn.artifacts.bank.BankState
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.raid.Raid
import com.tellenn.artifacts.api.model.raid.RaidSchedule
import com.tellenn.artifacts.api.model.raid.RaidStatus
import com.tellenn.artifacts.api.model.raid.RaidWeekday
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.engine.CharacterManager
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.observability.ApiErrorRecord
import com.tellenn.artifacts.observability.ApiErrorStore
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.engine.ObjectiveTracker
import com.tellenn.artifacts.pilot.RaidEncounter
import com.tellenn.artifacts.pilot.RaidPhase
import com.tellenn.artifacts.pilot.RaidService
import com.tellenn.artifacts.realtime.ActiveEventState
import com.tellenn.artifacts.services.BankErrand
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.simulation.EquippedPotion
import com.tellenn.artifacts.support.FakeWorldEventStore
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleActiveEvent
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	/** A scripted [GameApi]: the crew's character data plus the bank page. */
	private fun gameApi(characters: Map<String, Character>, bank: Map<String, Int>): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when {
				path == "my/characters" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(ListSerializer(Character.serializer())),
						GameEnvelope(CharacterRoster.all.map { characters.getValue(it.name) }),
					),
				)

				path.startsWith("characters/") -> {
					val name = path.removePrefix("characters/")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Character.serializer()),
							GameEnvelope(characters[name] ?: error("unexpected character: $name")),
						),
					)
				}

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

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	private fun service(
		gameApi: GameApi,
		pool: WorkPool,
		manager: CharacterManager,
		store: FakeWorldEventStore = FakeWorldEventStore(),
		activeEvents: ActiveEventState = ActiveEventState(),
		apiErrors: ApiErrorStore = FakeApiErrorStore(),
		raids: RaidService = mock(RaidService::class.java),
		bankState: BankState = PassthroughBankState(gameApi),
		catalog: CatalogCache = mock(CatalogCache::class.java),
		snapshots: CharacterSnapshots = mock(CharacterSnapshots::class.java),
		allowances: RateLimitReportService = RateLimitReportService(
			RateLimitTracker(),
			gameApi,
			GameApiConfig(),
			RateLimitConfig(),
			ServerClock(),
		),
	) = ReportService(
		gameApi, pool, manager, BankService(gameApi, bankState), store, activeEvents, apiErrors, raids,
		MerchantService(
			gameApi,
			MovementService(gameApi, emptyWorld()),
			BankService(gameApi, bankState),
			BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, bankState)),
		),
		catalog,
		snapshots,
		ObjectiveService(ObjectiveTracker(), pool),
		allowances,
	)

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

	private fun raidBoss() = Monster(
		name = "Raid Boss",
		code = "raid_boss",
		level = 10,
		type = MonsterType.RAID_BOSS,
		hp = 10_000,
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
		drops = emptyList(),
	)

	private fun raidTile() = GameMap(
		mapId = 7,
		name = "Raid Lair",
		skin = "raid_x",
		x = 1,
		y = 2,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	@Test
	fun `the status lists every crew member and its live loop`() {
		val pool = WorkPool()
		val manager = CharacterManager()
		try {
			// Tellenn's loop is alive; the rest were never started.
			manager.start("Tellenn") { awaitCancellation() }

			val status = service(gameApi(emptyMap(), emptyMap()), pool, manager).status()

			assertEquals(5, status.characters.size)
			val tellenn = status.characters.single { it.name == "Tellenn" }
			assertTrue(tellenn.loopRunning, "the started loop shows as running")
			assertEquals("MINER", tellenn.role)
			assertEquals("Au repos", tellenn.objective, "nothing is running: the idle label")
			status.characters.filter { it.name != "Tellenn" }.forEach {
				assertFalse(it.loopRunning, "${it.name} was never started")
			}
		} finally {
			manager.close()
		}
	}

	@Test
	fun `the queue view carries the locks and the live progress`() {
		val pool = WorkPool()
		pool.queueWork("Renoir", "copper", 300, goal = "copper_sword")
		val claimed = pool.claim("Tellenn")!!

		val views = service(gameApi(emptyMap(), emptyMap()), pool, CharacterManager()).queue()

		assertEquals(4, views.size, "300 units split into 80/80/80/60")
		assertEquals(ChunkState.LOCKED.name, views.first { it.id == claimed.id }.state)
		assertEquals("Tellenn", views.first { it.id == claimed.id }.claimedBy, "the lock is visible")
		assertEquals(0, views.first { it.id == claimed.id }.banked)
		val open = views.filter { it.id != claimed.id }
		assertEquals(3, open.size)
		assertTrue(open.all { it.state == ChunkState.OPEN.name && it.claimedBy == null })
		assertEquals(300, views.sumOf { it.quantity })
		assertTrue(views.all { it.goal == "copper_sword" }, "the view carries the origin's goal")
	}

	@Test
	fun `the characters view carries fresh live data`() = runTest {
		val crew = CharacterRoster.all.map { definition ->
			definition.name to sampleCharacter(
				name = definition.name,
				gold = 100 + definition.role.ordinal,
				inventory = listOf(InventorySlot(slot = 0, code = "copper", quantity = 3)),
			)
		}.toMap()

		val statuses = service(gameApi(crew, emptyMap()), WorkPool(), CharacterManager()).characters()

		assertEquals(5, statuses.size)
		val tellenn = statuses.single { it.name == "Tellenn" }
		assertEquals("MINER", tellenn.role)
		assertEquals(104, tellenn.gold)
		assertEquals(listOf(InventorySlotView(slot = 0, code = "copper", quantity = 3)), tellenn.inventory)
		assertEquals(1, tellenn.skills["mining"], "the skill levels come through the map")
	}

	@Test
	fun `the bank view is the shared stock with gold, biggest stacks first`() = runTest {
		val state = object : BankState {
			override suspend fun contents() = mapOf("copper_bar" to 4, "copper" to 30)
			override suspend fun gold() = 1234
			override suspend fun resync() = Unit
			override suspend fun deposited(items: List<SimpleItem>, gold: Int) = Unit
			override suspend fun withdrawn(items: List<SimpleItem>, gold: Int) = Unit
		}
		val view = service(
			gameApi(emptyMap(), mapOf("copper_bar" to 4, "copper" to 30)),
			WorkPool(),
			CharacterManager(),
			bankState = state,
		).bank()

		assertEquals(1234, view.gold)
		assertEquals(
			listOf(BankItemView("copper", 30), BankItemView("copper_bar", 4)),
			view.items,
		)
	}

	@Test
	fun `the events view returns the latest feed and the separate active view`() = runTest {
		val store = FakeWorldEventStore()
		store.append("announcement", """{"message":"maintenance"}""")
		store.append("account_log", """{"character":"Tellenn"}""")
		val active = sampleActiveEvent(code = "goblin", mapId = 7, x = 4, y = 5)
		val activeEvents = ActiveEventState().apply { spawn(active) }

		val report = service(
			gameApi(emptyMap(), emptyMap()),
			WorkPool(),
			CharacterManager(),
			store,
			activeEvents,
		).events(limit = 1)

		assertEquals(1, report.events.size)
		assertEquals("account_log", report.events.single().type)
		assertEquals("""{"character":"Tellenn"}""", report.events.single().payload)
		assertEquals(1, report.activeEvents.size)
		assertEquals("goblin", report.activeEvents.single().code)
		assertEquals(7, report.activeEvents.single().map.mapId)
		assertEquals(4, report.activeEvents.single().map.x)
		assertEquals(5, report.activeEvents.single().map.y)
	}

	@Test
	fun `the history view decodes account logs and filters by character`() = runTest {
		val store = FakeWorldEventStore()
		store.append("announcement", """{"message":"maintenance"}""")
		store.append(
			"account_log",
			"""{"character":"Kepo","account":"Tellenn","type":"gathering","description":"Mined copper","content":{},"cooldown":2,"created_at":"2026-12-01T00:00:00Z"}""",
		)
		store.append(
			"account_log",
			"""{"character":"Cloud","account":"Tellenn","type":"fight","description":"Fought a chicken","content":{},"cooldown":5,"created_at":"2026-12-01T00:01:00Z"}""",
		)
		val reports = service(gameApi(emptyMap(), emptyMap()), WorkPool(), CharacterManager(), store)

		val history = reports.history()

		assertEquals(listOf("Cloud", "Kepo"), history.map { it.character }, "only account logs, newest first")
		assertEquals("fight", history.first().type, "the wire-style type name")
		assertEquals("Fought a chicken", history.first().description)

		val kepo = reports.history(character = "Kepo")
		assertEquals(listOf("Kepo"), kepo.map { it.character }, "the character filter narrows the feed")
	}

	@Test
	fun `the error view exposes the persisted API failures`() = runTest {
		val apiErrors = FakeApiErrorStore()
		apiErrors.records += ApiErrorRecord(
			ApiErrorReport(
				occurredAt = Instant.parse("2026-12-07T12:00:00Z"),
				method = "POST",
				path = "my/Kepo/action/move",
				params = mapOf("x" to "1"),
				statusCode = 422,
				errorCode = 422,
				message = "invalid payload",
				errorData = null,
				requestBody = """{"x":1}""",
				responseBody = """{"error":{}}""",
				character = "Kepo",
				exception = null,
				stackTrace = null,
			),
		)

		val views = service(
			gameApi(emptyMap(), emptyMap()),
			WorkPool(),
			CharacterManager(),
			apiErrors = apiErrors,
		).apiErrors()

		assertEquals(1, views.size)
		assertEquals("my/Kepo/action/move", views.single().path)
		assertEquals(422, views.single().statusCode)
		assertEquals("Kepo", views.single().character)
	}

	@Test
	fun `the raids view maps the armed run`() {
		val plan = RaidEncounter(
			raid = raid(),
			boss = raidBoss(),
			target = raidTile(),
			leader = "Tellenn",
			participants = listOf("Tellenn", "Renoir", "Tellenn"),
			armedAt = Instant.parse("2026-12-09T20:55:00Z"),
			potions = mapOf(
				"Tellenn" to listOf(
					EquippedPotion(name = "Health Potion", code = "health_potion", effects = emptyList(), quantity = 5),
				),
			),
		)
		plan.ready += listOf("Renoir", "Tellenn")
		plan.rested += "Tellenn"
		plan.fights = 3
		plan.phase = RaidPhase.FIGHTING
		val raids = mock(RaidService::class.java)
		`when`(raids.encounter).thenReturn(plan)

		val view = service(
			gameApi(emptyMap(), emptyMap()),
			WorkPool(),
			CharacterManager(),
			raids = raids,
		).raids()

		val run = assertNotNull(view.run)
		assertEquals("test_raid", run.raid)
		assertEquals("Test Raid", run.raidName)
		assertEquals("raid_boss", run.boss)
		assertEquals("Raid Boss", run.bossName)
		assertEquals(10, run.bossLevel)
		assertEquals("FIGHTING", run.phase)
		assertEquals("Tellenn", run.leader)
		assertEquals(listOf("Tellenn", "Renoir", "Tellenn"), run.participants)
		assertEquals(listOf("Renoir", "Tellenn"), run.ready, "sorted for a stable payload")
		assertEquals(listOf("Tellenn"), run.rested)
		assertEquals(3, run.fights)
		assertEquals(Instant.parse("2026-12-09T20:55:00Z"), run.armedAt)
		assertEquals(RaidMapView(7, 1, 2), run.target)
		assertEquals(mapOf("Tellenn" to listOf(RaidPotionView("health_potion", 5))), run.potions)
	}

	@Test
	fun `the raids view is idle without an armed run`() {
		val view = service(gameApi(emptyMap(), emptyMap()), WorkPool(), CharacterManager()).raids()

		assertNull(view.run)
	}
}

/** In-memory [ApiErrorStore] for the report tests. */
private class FakeApiErrorStore : ApiErrorStore {
	val records = mutableListOf<ApiErrorRecord>()

	override suspend fun record(report: ApiErrorReport) {
		records += ApiErrorRecord(report)
	}

	override suspend fun recent(limit: Int): List<ApiErrorRecord> = records.take(limit)
}
