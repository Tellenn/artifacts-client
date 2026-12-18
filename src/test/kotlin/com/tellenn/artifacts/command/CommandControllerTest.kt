package com.tellenn.artifacts.command

import com.tellenn.artifacts.pilot.ManualTaskService
import kotlinx.coroutines.runBlocking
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
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant

/**
 * The command routes over the real application context, with the manual lane
 * mocked: the HTTP contract (JSON shape, validation, 202) is what matters
 * here, the execution is [com.tellenn.artifacts.pilot.ManualTaskServiceTest]'s.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CommandControllerTest @Autowired constructor(
	private val mockMvc: MockMvc,
) {

	@MockitoBean
	private lateinit var manualTasks: ManualTaskService

	private val submittedAt = Instant.parse("2026-12-08T10:00:00Z")

	@Test
	fun `a valid GE command is accepted and queued`() {
		val command = ManualCommand(action = GeAction.CANCEL, orderId = "o1")
		stub(ManualOrder.GRAND_EXCHANGE, command)

		mockMvc.post("/commands/grand-exchange") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"action":"CANCEL","orderId":"o1"}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("GRAND_EXCHANGE") }
			jsonPath("$.command.action") { value("CANCEL") }
			jsonPath("$.command.orderId") { value("o1") }
			jsonPath("$.state") { value("QUEUED") }
		}

		verifyOrder(ManualOrder.GRAND_EXCHANGE, command)
	}

	@Test
	fun `a valid merchant purchase is accepted and queued`() {
		val command = ManualCommand(npc = "merchant", code = "merchant_dust", quantity = 3)
		stub(ManualOrder.MERCHANT_BUY, command)

		mockMvc.post("/commands/merchant-buy") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"npc":"merchant","code":"merchant_dust","quantity":3}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("MERCHANT_BUY") }
			jsonPath("$.command.npc") { value("merchant") }
			jsonPath("$.command.quantity") { value(3) }
			jsonPath("$.state") { value("QUEUED") }
		}

		verifyOrder(ManualOrder.MERCHANT_BUY, command)
	}

	@Test
	fun `every manual route is accepted and queued as its own order kind`() {
		val gather = ManualCommand(code = "copper_ore", character = "Kepo")
		val fight = ManualCommand(monster = "boss_x")
		val assemble = ManualCommand(monster = "boss_x")
		val grind = ManualCommand(monster = "chicken", code = "chicken_wing", quantity = 5)
		val sell = ManualCommand(npc = "merchant", code = "merchant_dust", quantity = 3)
		stub(ManualOrder.GATHER, gather)
		stub(ManualOrder.FIGHT, fight)
		stub(ManualOrder.GROUP_UP, assemble)
		stub(ManualOrder.GRIND, grind)
		stub(ManualOrder.MERCHANT_SELL, sell)

		mockMvc.post("/commands/gather") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"code":"copper_ore","character":"Kepo"}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("GATHER") }
		}
		mockMvc.post("/commands/fight") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"monster":"boss_x"}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("FIGHT") }
		}
		mockMvc.post("/commands/group-up") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"monster":"boss_x"}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("GROUP_UP") }
		}
		mockMvc.post("/commands/grind") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"monster":"chicken","code":"chicken_wing","quantity":5}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("GRIND") }
		}
		mockMvc.post("/commands/merchant-sell") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"npc":"merchant","code":"merchant_dust","quantity":3}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("MERCHANT_SELL") }
		}

		verifyOrder(ManualOrder.GATHER, gather)
		verifyOrder(ManualOrder.FIGHT, fight)
		verifyOrder(ManualOrder.GROUP_UP, assemble)
		verifyOrder(ManualOrder.GRIND, grind)
		verifyOrder(ManualOrder.MERCHANT_SELL, sell)
	}

	@Test
	fun `a valid bank destroy is accepted and queued`() {
		val command = ManualCommand(code = "iron_ore", quantity = 2)
		stub(ManualOrder.BANK_DESTROY, command)

		mockMvc.post("/commands/bank-destroy") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"code":"iron_ore","quantity":2}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("BANK_DESTROY") }
			jsonPath("$.command.code") { value("iron_ore") }
			jsonPath("$.command.quantity") { value(2) }
			jsonPath("$.state") { value("QUEUED") }
		}

		verifyOrder(ManualOrder.BANK_DESTROY, command)
	}

	@Test
	fun `a valid bank use is accepted and queued`() {
		val command = ManualCommand(code = "small_health_potion", quantity = 1, character = "Cloud")
		stub(ManualOrder.BANK_USE, command)

		mockMvc.post("/commands/bank-use") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"code":"small_health_potion","quantity":1,"character":"Cloud"}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("BANK_USE") }
			jsonPath("$.command.code") { value("small_health_potion") }
			jsonPath("$.command.character") { value("Cloud") }
			jsonPath("$.state") { value("QUEUED") }
		}

		verifyOrder(ManualOrder.BANK_USE, command)
	}

	@Test
	fun `a bank action without a quantity is rejected with 400 and never queued`() {
		mockMvc.post("/commands/bank-use") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"code":"small_health_potion"}"""
		}.andExpect {
			status { isBadRequest() }
		}

		verifyNoInteractions(manualTasks)
	}

	@Test
	fun `a craft command is accepted and queued`() {
		val command = ManualCommand(code = "iron_sword", quantity = 1)
		stub(ManualOrder.CRAFT, command)

		mockMvc.post("/commands/craft") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"code":"iron_sword","quantity":1}"""
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.order") { value("CRAFT") }
			jsonPath("$.command.code") { value("iron_sword") }
			jsonPath("$.state") { value("QUEUED") }
		}

		verifyOrder(ManualOrder.CRAFT, command)
	}

	@Test
	fun `a craft without an item is rejected with 400 and never queued`() {
		mockMvc.post("/commands/craft") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"quantity":1}"""
		}.andExpect {
			status { isBadRequest() }
		}

		verifyNoInteractions(manualTasks)
	}

	@Test
	fun `the craft family serves only craft orders, waiting included`() {
		val craft = ManualTaskReport(
			id = 9,
			order = ManualOrder.CRAFT,
			command = ManualCommand(code = "iron_sword"),
			runner = "Renoir",
			state = ManualTaskState.WAITING,
			submittedAt = submittedAt,
			detail = "waiting for materials: copper_ore",
		)
		val gather = ManualTaskReport(
			id = 8,
			order = ManualOrder.GATHER,
			command = ManualCommand(code = "copper_ore"),
			runner = "Tellenn",
			state = ManualTaskState.DONE,
			submittedAt = submittedAt,
			finishedAt = submittedAt,
		)
		`when`(manualTasks.reports()).thenReturn(listOf(craft, gather))

		mockMvc.get("/commands/craft") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$[0].order") { value("CRAFT") }
			jsonPath("$[0].state") { value("WAITING") }
			jsonPath("$[0].detail") { value("waiting for materials: copper_ore") }
			jsonPath("$[1]") { doesNotExist() }
		}
	}

	@Test
	fun `an incomplete GE command is rejected with 400 and never queued`() {
		mockMvc.post("/commands/grand-exchange") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"action":"BUY","quantity":2}"""
		}.andExpect {
			status { isBadRequest() }
		}

		verifyNoInteractions(manualTasks)
	}

	@Test
	fun `an incomplete merchant purchase is rejected with 400 and never queued`() {
		mockMvc.post("/commands/merchant-buy") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"npc":"merchant","code":"merchant_dust","quantity":0}"""
		}.andExpect {
			status { isBadRequest() }
		}

		verifyNoInteractions(manualTasks)
	}

	@Test
	fun `an incomplete manual order is rejected with 400 and never queued`() {
		mockMvc.post("/commands/grind") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"monster":"chicken"}"""
		}.andExpect {
			status { isBadRequest() }
		}

		verifyNoInteractions(manualTasks)
	}

	@Test
	fun `the report endpoints serve the recent orders, the family GETs filtered`() {
		val ge = ManualTaskReport(
			id = 7,
			order = ManualOrder.GRAND_EXCHANGE,
			command = ManualCommand(action = GeAction.CANCEL, orderId = "o1"),
			runner = "Aerith",
			state = ManualTaskState.FAILED,
			submittedAt = submittedAt,
			finishedAt = submittedAt,
			detail = "HTTP 404 (404): Order not found.",
		)
		val gather = ManualTaskReport(
			id = 8,
			order = ManualOrder.GATHER,
			command = ManualCommand(code = "copper_ore"),
			runner = "Tellenn",
			state = ManualTaskState.DONE,
			submittedAt = submittedAt,
			finishedAt = submittedAt,
			detail = "gathered 80 ×\"copper_ore\" at \"copper_rocks\"",
		)
		`when`(manualTasks.reports()).thenReturn(listOf(gather, ge))

		mockMvc.get("/commands/grand-exchange") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$[0].id") { value(7) }
			jsonPath("$[0].command.action") { value("CANCEL") }
			jsonPath("$[0].state") { value("FAILED") }
			jsonPath("$[0].detail") { value("HTTP 404 (404): Order not found.") }
			jsonPath("$[1]") { doesNotExist() }
		}

		mockMvc.get("/commands/manual") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$[0].order") { value("GATHER") }
			jsonPath("$[1].order") { value("GRAND_EXCHANGE") }
		}
	}

	@Test
	fun `one order is served by id, an unknown id is 404`() {
		val report = ManualTaskReport(
			id = 8,
			order = ManualOrder.GATHER,
			command = ManualCommand(code = "copper_ore"),
			runner = "Tellenn",
			state = ManualTaskState.DONE,
			submittedAt = submittedAt,
			finishedAt = submittedAt,
			detail = "gathered 80 ×\"copper_ore\" at \"copper_rocks\"",
		)
		`when`(manualTasks.report(8)).thenReturn(report)

		mockMvc.get("/commands/manual/8") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$.id") { value(8) }
			jsonPath("$.state") { value("DONE") }
			jsonPath("$.detail") { value("gathered 80 ×\"copper_ore\" at \"copper_rocks\"") }
		}

		mockMvc.get("/commands/manual/9") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isNotFound() }
		}
	}

	@Test
	fun `a queued order is cancelled by id, started or unknown ones are refused`() {
		val queued = ManualTaskReport(
			id = 8,
			order = ManualOrder.GATHER,
			command = ManualCommand(code = "copper_ore"),
			runner = "Tellenn",
			state = ManualTaskState.QUEUED,
			submittedAt = submittedAt,
		)
		`when`(manualTasks.report(8)).thenReturn(queued)
		`when`(manualTasks.cancel(8)).thenReturn(
			queued.copy(state = ManualTaskState.CANCELLED, finishedAt = submittedAt, detail = "cancelled by the front-end"),
		)
		`when`(manualTasks.report(9)).thenReturn(queued.copy(id = 9, state = ManualTaskState.RUNNING))

		mockMvc.delete("/commands/manual/8") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isOk() }
			jsonPath("$.state") { value("CANCELLED") }
		}

		mockMvc.delete("/commands/manual/9") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isConflict() }
		}

		mockMvc.delete("/commands/manual/10") {
			accept = MediaType.APPLICATION_JSON
		}.andExpect {
			status { isNotFound() }
		}
	}

	@Test
	fun `an idempotency key header reaches the lane`() {
		val command = ManualCommand(code = "copper_ore")
		val report = ManualTaskReport(
			id = 5,
			order = ManualOrder.GATHER,
			command = command,
			runner = "Tellenn",
			state = ManualTaskState.QUEUED,
			submittedAt = submittedAt,
		)
		runBlocking { `when`(manualTasks.submit(ManualOrder.GATHER, command, "k1")).thenReturn(report) }

		mockMvc.post("/commands/gather") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"code":"copper_ore"}"""
			header("Idempotency-Key", "k1")
		}.andExpect {
			status { isAccepted() }
			jsonPath("$.id") { value(5) }
		}

		runBlocking { verify(manualTasks).submit(ManualOrder.GATHER, command, "k1") }
	}

	/** Stub the suspend submit: Mockito needs the call to happen inside a coroutine. */
	private fun stub(order: ManualOrder, command: ManualCommand) {
		val report = ManualTaskReport(
			id = 1,
			order = order,
			command = command,
			runner = "Cloud",
			state = ManualTaskState.QUEUED,
			submittedAt = submittedAt,
		)
		runBlocking { `when`(manualTasks.submit(order, command, null)).thenReturn(report) }
	}

	/** Verify the suspend submit: the call must happen inside a coroutine, like the stub. */
	private fun verifyOrder(order: ManualOrder, command: ManualCommand) {
		runBlocking { verify(manualTasks).submit(order, command, null) }
	}
}
