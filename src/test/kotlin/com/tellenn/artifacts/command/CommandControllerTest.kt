package com.tellenn.artifacts.command

import com.tellenn.artifacts.pilot.GeTaskService
import com.tellenn.artifacts.pilot.MerchantTaskService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant

/**
 * The command routes over the real application context, with the task
 * service mocked: the HTTP contract (JSON shape, validation, 202) is what
 * matters here, the execution is [com.tellenn.artifacts.pilot.GeTaskServiceTest]'s.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CommandControllerTest @Autowired constructor(
	private val mockMvc: MockMvc,
) {

	@MockitoBean
	private lateinit var geTasks: GeTaskService

	@MockitoBean
	private lateinit var merchantTasks: MerchantTaskService

	private val submittedAt = Instant.parse("2026-12-08T10:00:00Z")

	@Test
	fun `a valid GE command is accepted and queued`() {
		val command = GeCommand(GeAction.CANCEL, orderId = "o1")
		`when`(geTasks.submit(command)).thenReturn(
			GeTaskReport(id = 1, command = command, state = GeTaskState.QUEUED, submittedAt = submittedAt),
		)

		mockMvc.post("/commands/grand-exchange") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"action":"CANCEL","orderId":"o1"}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.id") { value(1) }
			jsonPath("$.command.action") { value("CANCEL") }
			jsonPath("$.command.orderId") { value("o1") }
			jsonPath("$.state") { value("QUEUED") }
		}

		verify(geTasks).submit(command)
	}

	@Test
	fun `an incomplete GE command is rejected with 400 and never queued`() {
		mockMvc.post("/commands/grand-exchange") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"action":"BUY","quantity":2}"""
		}.andExpect {
			status { isBadRequest() }
		}

		verifyNoInteractions(geTasks)
	}

	@Test
	fun `a valid merchant purchase is accepted and queued`() {
		val command = MerchantCommand(npc = "merchant", code = "merchant_dust", quantity = 3)
		`when`(merchantTasks.submit(command)).thenReturn(
			MerchantTaskReport(id = 2, command = command, state = MerchantTaskState.QUEUED, submittedAt = submittedAt),
		)

		mockMvc.post("/commands/merchant-buy") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"npc":"merchant","code":"merchant_dust","quantity":3}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.id") { value(2) }
			jsonPath("$.command.npc") { value("merchant") }
			jsonPath("$.command.code") { value("merchant_dust") }
			jsonPath("$.command.quantity") { value(3) }
			jsonPath("$.state") { value("QUEUED") }
		}

		verify(merchantTasks).submit(command)
	}

	@Test
	fun `an incomplete merchant purchase is rejected with 400 and never queued`() {
		mockMvc.post("/commands/merchant-buy") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"npc":"merchant","code":"merchant_dust","quantity":0}"""
		}.andExpect {
			status { isBadRequest() }
		}

		verifyNoInteractions(merchantTasks)
	}

	@Test
	fun `the merchant report endpoint serves the recent purchases`() {
		val command = MerchantCommand(npc = "merchant", code = "merchant_dust", quantity = 1)
		`when`(merchantTasks.reports()).thenReturn(
			listOf(
				MerchantTaskReport(
					id = 3,
					command = command,
					state = MerchantTaskState.FAILED,
					submittedAt = submittedAt,
					finishedAt = submittedAt,
					detail = "no listing: \"merchant_dust\" is not sold by \"merchant\"",
				),
			),
		)

		mockMvc.get("/commands/merchant-buy") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$[0].id") { value(3) }
			jsonPath("$[0].command.npc") { value("merchant") }
			jsonPath("$[0].state") { value("FAILED") }
			jsonPath("$[0].detail") { value("no listing: \"merchant_dust\" is not sold by \"merchant\"") }
		}
	}

	@Test
	fun `the report endpoint serves the recent tasks with their outcome`() {
		val command = GeCommand(GeAction.CREATE_SELL, code = "sunflower", quantity = 3, price = 12)
		`when`(geTasks.reports()).thenReturn(
			listOf(
				GeTaskReport(
					id = 7,
					command = command,
					state = GeTaskState.FAILED,
					submittedAt = submittedAt,
					finishedAt = submittedAt,
					detail = "HTTP 404 (404): Order not found.",
				),
			),
		)

		mockMvc.get("/commands/grand-exchange") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$[0].id") { value(7) }
			jsonPath("$[0].command.action") { value("CREATE_SELL") }
			jsonPath("$[0].command.code") { value("sunflower") }
			jsonPath("$[0].state") { value("FAILED") }
			jsonPath("$[0].detail") { value("HTTP 404 (404): Order not found.") }
		}
	}
}
