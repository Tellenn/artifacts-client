package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.engine.CharacterManager
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.realtime.ActiveEventState
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.support.FakeWorldEventStore
import com.tellenn.artifacts.support.sampleActiveEvent
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReportServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	/** A scripted [GameApi]: the crew's character data plus the bank page. */
	private fun gameApi(characters: Map<String, Character>, bank: Map<String, Int>): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when {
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
		bus: InterCharacterBus,
		manager: CharacterManager,
		store: FakeWorldEventStore = FakeWorldEventStore(),
		activeEvents: ActiveEventState = ActiveEventState(),
	) = ReportService(gameApi, bus, manager, BankService(gameApi), store, activeEvents)

	@Test
	fun `the status lists every crew member and its live loop`() {
		val bus = InterCharacterBus()
		val manager = CharacterManager()
		try {
			// Gustave's loop is alive; the rest were never started.
			manager.start("Gustave") { awaitCancellation() }

			val status = service(gameApi(emptyMap(), emptyMap()), bus, manager).status()

			assertEquals(5, status.characters.size)
			val gustave = status.characters.single { it.name == "Gustave" }
			assertTrue(gustave.loopRunning, "the started loop shows as running")
			assertEquals("MINER", gustave.role)
			status.characters.filter { it.name != "Gustave" }.forEach {
				assertFalse(it.loopRunning, "${it.name} was never started")
			}
		} finally {
			manager.close()
		}
	}

	@Test
	fun `the queue view carries the locks and the live progress`() {
		val bus = InterCharacterBus()
		bus.queueWork("Gustave", "Renoir", "copper", 300)
		val claimed = bus.claim("Gustave")!!

		val views = service(gameApi(emptyMap(), emptyMap()), bus, CharacterManager()).queue()

		assertEquals(4, views.size, "300 units split into 80/80/80/60")
		assertEquals(ChunkState.LOCKED.name, views.first { it.id == claimed.id }.state)
		assertEquals("Gustave", views.first { it.id == claimed.id }.claimedBy, "the lock is visible")
		assertEquals(0, views.first { it.id == claimed.id }.banked)
		val open = views.filter { it.id != claimed.id }
		assertEquals(3, open.size)
		assertTrue(open.all { it.state == ChunkState.OPEN.name && it.claimedBy == null })
		assertEquals(300, views.sumOf { it.quantity })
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

		val statuses = service(gameApi(crew, emptyMap()), InterCharacterBus(), CharacterManager()).characters()

		assertEquals(5, statuses.size)
		val gustave = statuses.single { it.name == "Gustave" }
		assertEquals("MINER", gustave.role)
		assertEquals(104, gustave.gold)
		assertEquals(listOf(InventorySlotView(slot = 0, code = "copper", quantity = 3)), gustave.inventory)
		assertEquals(1, gustave.skills["mining"], "the skill levels come through the map")
	}

	@Test
	fun `the bank view is the shared stock, biggest stacks first`() = runTest {
		val views = service(
			gameApi(emptyMap(), mapOf("copper_bar" to 4, "copper" to 30)),
			InterCharacterBus(),
			CharacterManager(),
		).bank()

		assertEquals(
			listOf(BankItemView("copper", 30), BankItemView("copper_bar", 4)),
			views,
		)
	}

	@Test
	fun `the events view returns the latest feed and the separate active view`() = runTest {
		val store = FakeWorldEventStore()
		store.append("announcement", """{"message":"maintenance"}""")
		store.append("account_log", """{"character":"Gustave"}""")
		val active = sampleActiveEvent(code = "goblin", mapId = 7, x = 4, y = 5)
		val activeEvents = ActiveEventState().apply { spawn(active) }

		val report = service(
			gameApi(emptyMap(), emptyMap()),
			InterCharacterBus(),
			CharacterManager(),
			store,
			activeEvents,
		).events(limit = 1)

		assertEquals(1, report.events.size)
		assertEquals("account_log", report.events.single().type)
		assertEquals("""{"character":"Gustave"}""", report.events.single().payload)
		assertEquals(1, report.activeEvents.size)
		assertEquals("goblin", report.activeEvents.single().code)
		assertEquals(7, report.activeEvents.single().map.mapId)
		assertEquals(4, report.activeEvents.single().map.x)
		assertEquals(5, report.activeEvents.single().map.y)
	}
}
