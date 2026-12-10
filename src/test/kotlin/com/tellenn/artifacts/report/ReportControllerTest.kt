package com.tellenn.artifacts.report

import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.api.ApiErrorReport
import com.tellenn.artifacts.observability.ApiErrorRecord
import com.tellenn.artifacts.observability.ApiErrorStore
import com.tellenn.artifacts.realtime.WorldEventRecord
import com.tellenn.artifacts.realtime.WorldEventStore
import kotlinx.coroutines.runBlocking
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

	@Test
	fun `the queue endpoint serves the work chunks with their locks`() {
		bus.queueWork("Tellenn", "Renoir", "copper", 80)
		bus.claim("Tellenn")

		mockMvc.get("/report/queue") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$[0].recipient") { value("Tellenn") }
			jsonPath("$[0].requester") { value("Renoir") }
			jsonPath("$[0].itemCode") { value("copper") }
			jsonPath("$[0].quantity") { value(80) }
			jsonPath("$[0].banked") { value(0) }
			jsonPath("$[0].state") { value("LOCKED") }
			jsonPath("$[0].claimedBy") { value("Tellenn") }
		}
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
			jsonPath("$.characters[4].name") { value("Tellenn") }
			jsonPath("$.characters[4].role") { value("MINER") }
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
}
