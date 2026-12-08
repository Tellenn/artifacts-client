package com.tellenn.artifacts.command

import com.tellenn.artifacts.pilot.GeTaskService
import com.tellenn.artifacts.pilot.MerchantTaskService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * The manual command API (roadmap #10, #12), under `/commands` — the
 * front-end's way to steer the crew. No auth, like the report API
 * (docs/deployment.md).
 *
 * - `POST /commands/grand-exchange` queues a GE task for the alchemist and
 *   interrupts her current pass — 202 with the task's report;
 * - `GET /commands/grand-exchange` lists the recent GE tasks, newest first,
 *   with their state and outcome;
 * - `POST /commands/merchant-buy` queues a manual NPC merchant purchase for
 *   the alchemist (same interrupt lane) — 202 with the task's report;
 * - `GET /commands/merchant-buy` lists the recent merchant purchases.
 */
@RestController
@RequestMapping("/commands")
class CommandController(
	private val geTasks: GeTaskService,
	private val merchantTasks: MerchantTaskService,
) {

	@PostMapping("/grand-exchange")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun submit(@RequestBody command: GeCommand): GeTaskReport {
		val valid = try {
			command.validated()
		} catch (invalid: IllegalArgumentException) {
			throw ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.message)
		}
		return geTasks.submit(valid)
	}

	@GetMapping("/grand-exchange")
	fun reports(): List<GeTaskReport> = geTasks.reports()

	@PostMapping("/merchant-buy")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun submitMerchant(@RequestBody command: MerchantCommand): MerchantTaskReport {
		val valid = try {
			command.validated()
		} catch (invalid: IllegalArgumentException) {
			throw ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.message)
		}
		return merchantTasks.submit(valid)
	}

	@GetMapping("/merchant-buy")
	fun merchantReports(): List<MerchantTaskReport> = merchantTasks.reports()
}
