package com.tellenn.artifacts.command

import com.tellenn.artifacts.pilot.ManualTaskService
import kotlinx.coroutines.runBlocking
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import kotlin.time.Duration.Companion.seconds

/**
 * The manual command API (roadmap #10, #11, #12), under `/commands` — the
 * front-end's way to steer the crew. No auth, like the report API
 * (docs/deployment.md). Every POST queues a [ManualOrder] in the one manual
 * lane ([ManualTaskService]) and answers 202 with its report; an invalid
 * command is a 400. An order that is valid but impossible in the world (a
 * monster too strong, a merchant without a tile) is reported FAILED by the
 * lane, not rejected here.
 *
 * - `POST /commands/grand-exchange` `{action, orderId?, code?, quantity?, price?}`
 * - `POST /commands/merchant-buy` / `POST /commands/merchant-sell` `{npc, code, quantity}`
 * - `POST /commands/gather` `{code, quantity?}`
 * - `POST /commands/fight` `{monster}`
 * - `POST /commands/group-up` `{monster}` (the boss to assemble the crew on)
 * - `POST /commands/grind` `{monster, code, quantity}`
 * - `POST /commands/craft` `{code, quantity?, character?}` (missing materials are
 *   delegated to the shared pool; the order waits and retries until they land)
 * - `POST /commands/bank-use` / `POST /commands/bank-destroy` `{code, quantity, character?}`
 *   (the units are withdrawn from the shared bank, then used or destroyed)
 * - every order accepts an optional `character` overriding the role routing,
 *   and an `Idempotency-Key` header (a retried submission replays the original
 *   report instead of queuing twice);
 * - `GET /commands/manual` lists every recent order, and the per-family GETs
 *   (`/grand-exchange`, `/merchant-buy`) filter it, newest first;
 * - `GET /commands/manual/{id}` serves one order, `?wait=true` waiting for it
 *   to end (bounded by `timeoutSeconds`, default 60, max [MAX_WAIT_SECONDS]);
 * - `DELETE /commands/manual/{id}` cancels a still-queued order.
 */
@RestController
@RequestMapping("/commands")
class CommandController(
	private val manualTasks: ManualTaskService,
) {

	@PostMapping("/grand-exchange")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun submitGrandExchange(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.GRAND_EXCHANGE, command, key)

	@GetMapping("/grand-exchange")
	fun grandExchangeReports(): List<ManualTaskReport> = reportsOf(ManualOrder.GRAND_EXCHANGE)

	@PostMapping("/merchant-buy")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun submitMerchantBuy(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.MERCHANT_BUY, command, key)

	@GetMapping("/merchant-buy")
	fun merchantBuyReports(): List<ManualTaskReport> = reportsOf(ManualOrder.MERCHANT_BUY)

	@PostMapping("/merchant-sell")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun submitMerchantSell(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.MERCHANT_SELL, command, key)

	@PostMapping("/gather")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun gather(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.GATHER, command, key)

	@PostMapping("/fight")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun fight(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.FIGHT, command, key)

	@PostMapping("/group-up")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun groupUp(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.GROUP_UP, command, key)

	@PostMapping("/grind")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun grind(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.GRIND, command, key)

	@PostMapping("/craft")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun craft(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.CRAFT, command, key)

	@GetMapping("/craft")
	fun craftReports(): List<ManualTaskReport> = reportsOf(ManualOrder.CRAFT)

	@PostMapping("/bank-use")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun bankUse(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.BANK_USE, command, key)

	@PostMapping("/bank-destroy")
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun bankDestroy(
		@RequestBody command: ManualCommand,
		@RequestHeader(name = IDEMPOTENCY_KEY, required = false) key: String?,
	): ManualTaskReport = submitManual(ManualOrder.BANK_DESTROY, command, key)

	@GetMapping("/manual")
	fun manualReports(): List<ManualTaskReport> = manualTasks.reports()

	/**
	 * One order by id; `wait=true` blocks until it ends (or `timeoutSeconds`
	 * elapses) and returns its latest state, so a caller can await instead of
	 * polling.
	 */
	@GetMapping("/manual/{id}")
	fun manualReport(
		@PathVariable id: Long,
		@RequestParam(defaultValue = "false") wait: Boolean,
		@RequestParam(defaultValue = "60") timeoutSeconds: Long,
	): ManualTaskReport {
		val report = if (wait) {
			val timeout = timeoutSeconds.coerceIn(1, MAX_WAIT_SECONDS).seconds
			runBlocking { manualTasks.await(id, timeout) }
		} else {
			manualTasks.report(id)
		} ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "no manual order $id")
		return report
	}

	/** Cancel a still-queued order: 200 with its CANCELLED report, 404 unknown, 409 already started or over. */
	@DeleteMapping("/manual/{id}")
	fun cancel(@PathVariable id: Long): ManualTaskReport {
		val existing = manualTasks.report(id)
			?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "no manual order $id")
		return manualTasks.cancel(id)
			?: throw ResponseStatusException(HttpStatus.CONFLICT, "order $id is already ${existing.state}")
	}

	/** The recent reports of one order family, newest first. */
	private fun reportsOf(order: ManualOrder): List<ManualTaskReport> =
		manualTasks.reports().filter { it.order == order }

	/**
	 * Validate and queue one manual order. Routing reads the resource catalog
	 * (which crew member owns a gather), so submission blocks its request
	 * thread briefly, like the report reads do.
	 */
	private fun submitManual(
		order: ManualOrder,
		command: ManualCommand,
		idempotencyKey: String?,
	): ManualTaskReport = try {
		val valid = command.validated(order)
		runBlocking { manualTasks.submit(order, valid, idempotencyKey) }
	} catch (invalid: IllegalArgumentException) {
		throw ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.message)
	}

	companion object {
		/** Longest a `wait=true` request may block (it holds its request thread). */
		const val MAX_WAIT_SECONDS = 300L

		/** Header carrying the caller's idempotency key, if any. */
		const val IDEMPOTENCY_KEY = "Idempotency-Key"
	}
}
