package com.tellenn.artifacts.report

import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.api.ApiErrorReport
import com.tellenn.artifacts.api.RateLimitTracker
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.realtime.CharacterSnapshotStore
import com.tellenn.artifacts.bank.BankState
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.observability.ApiErrorRecord
import com.tellenn.artifacts.observability.ApiErrorStore
import com.tellenn.artifacts.realtime.WorldEventRecord
import com.tellenn.artifacts.realtime.WorldEventStore
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.contains
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.Instant

/**
 * The report routes over the REAL application context — no game API
 * involved: the status reads only in-process state, and the queue test
 * queues its chunk on the real bus bean first.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ReportControllerTest @Autowired constructor(
	private val mockMvc: MockMvc,
	private val bus: InterCharacterBus,
) {

	@MockitoBean
	private lateinit var eventStore: WorldEventStore

	@MockitoBean
	private lateinit var apiErrorStore: ApiErrorStore

	@MockitoBean
	private lateinit var catalog: CatalogCache

	@MockitoBean
	private lateinit var bankState: BankState

	@Autowired
	private lateinit var snapshots: CharacterSnapshotStore

	@Autowired
	private lateinit var rateLimitTracker: RateLimitTracker

	@Test
	fun `the queue endpoint serves the work chunks with their locks`() {
		bus.queueWork("Renoir", "copper", 80)
		val chunk = bus.claim("Tellenn")!!
		bus.carried(chunk.id, 12)

		mockMvc.get("/report/queue") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$[0].requester") { value("Renoir") }
			jsonPath("$[0].itemCode") { value("copper") }
			jsonPath("$[0].quantity") { value(80) }
			jsonPath("$[0].banked") { value(0) }
			jsonPath("$[0].carried") { value(12) }
			jsonPath("$[0].state") { value("LOCKED") }
			jsonPath("$[0].claimedBy") { value("Tellenn") }
		}
	}

	@Test
	fun `the queue progress endpoint serves cumulative delivery per need`() {
		bus.queueWork("Renoir", "ash_wood", 160, goal = "oak_log")
		val chunk = bus.claim("Tellenn")!!
		bus.banked(chunk.id, 80)

		mockMvc.get("/report/queue/progress") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$[?(@.goal == 'oak_log')].itemCode") { value(contains("ash_wood")) }
			jsonPath("$[?(@.goal == 'oak_log')].delivered") { value(contains(80)) }
			jsonPath("$[?(@.goal == 'oak_log')].remaining") { value(contains(80)) }
			jsonPath("$[?(@.goal == 'oak_log')].total") { value(contains(160)) }
		}

		// The bus is shared with the other tests: finish the chunk so the queue
		// test still sees only its own entry.
		bus.banked(chunk.id, 80)
	}

	@Test
	fun `the events endpoint serves the recent feed and active view`() = runBlocking {
		val record = WorldEventRecord(
			type = "announcement",
			payload = """{"message":"maintenance"}""",
			receivedAt = Instant.parse("2026-12-01T00:00:00Z"),
		)
		`when`(eventStore.recent(2)).thenReturn(listOf(record))

		mockMvc.get("/report/events?limit=2") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$.events.length()") { value(1) }
			jsonPath("$.events[0].type") { value("announcement") }
			jsonPath("$.events[0].payload") { value("""{"message":"maintenance"}""") }
			jsonPath("$.events[0].receivedAt") { value("2026-12-01T00:00:00Z") }
			jsonPath("$.activeEvents.length()") { value(0) }
		}
		Unit
	}

	@Test
	fun `the errors endpoint serves the persisted API failures`() = runBlocking {
		val record = ApiErrorRecord(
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
		`when`(apiErrorStore.recent(2)).thenReturn(listOf(record))

		mockMvc.get("/report/errors?limit=2") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$[0].path") { value("my/Kepo/action/move") }
			jsonPath("$[0].statusCode") { value(422) }
			jsonPath("$[0].character") { value("Kepo") }
			jsonPath("$[0].params.x") { value("1") }
			jsonPath("$[0].requestBody") { value("""{"x":1}""") }
		}
		Unit
	}

	@Test
	fun `the history endpoint serves the decoded activity feed`() = runBlocking {
		val record = WorldEventRecord(
			type = "account_log",
			payload = """{"character":"Kepo","account":"Tellenn","type":"gathering","description":"Mined copper","content":{},"cooldown":2,"created_at":"2026-12-01T00:00:00Z"}""",
			receivedAt = Instant.parse("2026-12-01T00:00:01Z"),
		)
		`when`(eventStore.recent(2)).thenReturn(listOf(record))

		mockMvc.get("/report/history?limit=2") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$[0].character") { value("Kepo") }
			jsonPath("$[0].type") { value("gathering") }
			jsonPath("$[0].description") { value("Mined copper") }
		}
		Unit
	}

	@Test
	fun `the status endpoint lists the crew and its loop state`() {
		mockMvc.get("/report/status") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$.characters.length()") { value(5) }
			jsonPath("$.characters[0].name") { value("Kepo") }
			jsonPath("$.characters[0].role") { value("WOODWORKER") }
			jsonPath("$.characters[0].loopRunning") { value(false) }
			jsonPath("$.characters[0].objective") { value("Au repos") }
			jsonPath("$.characters[4].name") { value("Tellenn") }
			jsonPath("$.characters[4].role") { value("MINER") }
		}
	}

	@Test
	fun `the objectives endpoint serves one labelled entry per crew member`() {
		mockMvc.get("/report/objectives") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$.length()") { value(5) }
			jsonPath("$[0].character") { value("Kepo") }
			jsonPath("$[0].kind") { value("IDLE") }
			jsonPath("$[0].label") { value("Au repos") }
			jsonPath("$[0].updatedAt") { doesNotExist() }
			jsonPath("$[4].character") { value("Tellenn") }
		}
	}

	@Test
	fun `the raids endpoint is idle when no raid is armed`() {
		mockMvc.get("/report/raids") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			content { json("""{"run":null}""") }
		}
	}

	@Test
	fun `the bank endpoint serves gold and the biggest stacks first`() = runBlocking {
		`when`(bankState.gold()).thenReturn(1234)
		`when`(bankState.contents()).thenReturn(mapOf("copper" to 5, "iron" to 9))

		mockMvc.get("/report/bank") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$.gold") { value(1234) }
			jsonPath("$.items.length()") { value(2) }
			jsonPath("$.items[0].code") { value("iron") }
			jsonPath("$.items[0].quantity") { value(9) }
			jsonPath("$.items[1].code") { value("copper") }
		}
		Unit
	}

	@Test
	fun `the items endpoint serves the cached catalog with code and type filters`() = runBlocking {
		`when`(catalog.items()).thenReturn(
			listOf(
				Item(name = "Copper ore", code = "copper_ore", level = 1, type = "resource", subtype = "ore", description = "", tradeable = true),
				Item(name = "Copper bar", code = "copper_bar", level = 1, type = "resource", subtype = "bar", description = "", tradeable = true),
				Item(name = "Sword", code = "sword", level = 3, type = "weapon", subtype = "", description = "", tradeable = true),
			),
		)

		mockMvc.get("/report/items") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$.length()") { value(3) }
			jsonPath("$[0].code") { value("copper_bar") }
		}

		mockMvc.get("/report/items?code=copper_ore") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$.length()") { value(1) }
			jsonPath("$[0].name") { value("Copper ore") }
		}

		mockMvc.get("/report/items?type=resource") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$.length()") { value(2) }
		}
		Unit
	}

	@Test
	fun `the character detail endpoint serves the full snake_case snapshot`() {
		snapshots.put(sampleCharacter("Kepo", gold = 77, x = 3, y = 4))

		mockMvc.get("/report/characters/Kepo") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$.name") { value("Kepo") }
			jsonPath("$.gold") { value(77) }
			jsonPath("$.max_hp") { value(100) }
			jsonPath("$.inventory_max_items") { value(20) }
			jsonPath("$.x") { value(3) }
		}
	}

	@Test
	fun `the character detail endpoint is 404 outside the roster`() {
		mockMvc.get("/report/characters/Nobody") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isNotFound() }
		}
	}

	@Test
	fun `the rate-limit endpoint serves the shared snapshot with no-store`() {
		rateLimitTracker.observe(
			headersOf(
				"x-ratelimit-limit-minute" to listOf("100"),
				"x-ratelimit-remaining-minute" to listOf("42"),
				"x-ratelimit-reset-minute" to listOf(Instant.now().plusSeconds(30).epochSecond.toString()),
			),
			Instant.now(),
		)

		mockMvc.get("/report/rate-limit") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			header { string("Cache-Control", "no-store") }
			jsonPath("$.available") { value(true) }
			jsonPath("$.source") { value("OBSERVED_HEADERS") }
			jsonPath("$.stale") { value(false) }
			jsonPath("$.windows[0].window") { value("minute") }
			jsonPath("$.windows[0].limit") { value(100) }
			jsonPath("$.windows[0].remaining") { value(42) }
			jsonPath("$.windows[0].resetInSeconds") { exists() }
		}
	}
}
