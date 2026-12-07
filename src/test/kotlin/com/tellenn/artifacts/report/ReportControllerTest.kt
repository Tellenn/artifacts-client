package com.tellenn.artifacts.report

import com.tellenn.artifacts.engine.InterCharacterBus
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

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

	@Test
	fun `the queue endpoint serves the work chunks with their locks`() {
		bus.queueWork("Gustave", "Renoir", "copper", 80)
		bus.claim("Gustave")

		mockMvc.get("/report/queue") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$[0].recipient") { value("Gustave") }
			jsonPath("$[0].requester") { value("Renoir") }
			jsonPath("$[0].itemCode") { value("copper") }
			jsonPath("$[0].quantity") { value(80) }
			jsonPath("$[0].banked") { value(0) }
			jsonPath("$[0].state") { value("LOCKED") }
			jsonPath("$[0].claimedBy") { value("Gustave") }
		}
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
			jsonPath("$.characters[4].name") { value("Gustave") }
			jsonPath("$.characters[4].role") { value("MINER") }
		}
	}
}
