package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import kotlinx.coroutines.runBlocking
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/**
 * The report front-end's endpoints (roadmap #6), under `/report`:
 *
 * - `GET /report/status` — the crew and its loops (no game reads);
 * - `GET /report/objectives` — what each crew member is working toward (#23);
 * - `GET /report/queue` — the work queue with its locks and progress (#4);
 * - `GET /report/queue/progress` — cumulative delivery per material need (#4);
 * - `GET /report/raids` — the raid run in progress, if any (#9, no game reads);
 * - `GET /report/characters` — the crew's live data (fresh free reads);
 * - `GET /report/characters/{name}` — one crew member's full live data, in the
 *   same snake_case shape as the stream's snapshots;
 * - `GET /report/items?code=&type=` — the item catalog from the shared cache;
 * - `GET /report/stream` — the SSE push channel (#18): one `character` event
 *   per full character snapshot, no deltas;
 * - `GET /report/bank` — the shared bank's contents and gold balance;
 * - `GET /report/merchant-items` — NPC item listings (#11), the manual buy
 *   front-end's browse source;
 * - `GET /report/events` — the recent world-event feed and active events;
 * - `GET /report/errors` — the persisted API error log, newest first;
 * - `GET /report/history` — the crew's activity history (account logs,
 *   optionally filtered to one character);
 * - `GET /report/rate-limit` — the game-API allowance indicator (roadmap
 *   #24): remaining/limit per window, its age and staleness.
 *
 * Polling v1: the front-end fetches on its own cadence; `GET /report/stream`
 * is the push channel (roadmap #18), one-way (server → browser) while writes
 * stay on the command endpoints. No auth: the endpoints sit behind the
 * deployment's reverse proxy (docs/deployment.md), same as the actuator. The
 * game-reading endpoints block their request thread for a handful of free
 * reads — fine at report-polling rates.
 */
@RestController
@RequestMapping("/report")
class ReportController(
	private val reports: ReportService,
	private val streams: ReportStreamService,
) {

	@GetMapping("/status")
	fun status(): CrewStatus = reports.status()

	@GetMapping("/objectives")
	fun objectives(): List<CharacterObjectiveView> = reports.objectives()

	@GetMapping("/queue")
	fun queue(): List<WorkChunkView> = reports.queue()

	@GetMapping("/queue/progress")
	fun queueProgress(): List<WorkProgressView> = reports.queueProgress()

	@GetMapping("/raids")
	fun raids(): RaidReportView = reports.raids()

	@GetMapping("/characters")
	fun characters(): List<CharacterStatus> = runBlocking { reports.characters() }

	/**
	 * One crew member's full live data. Encoded with the stream's kotlinx JSON
	 * (not Jackson): the payload is exactly the snake_case `Character` shape
	 * the front already parses from `GET /report/stream`.
	 */
	@GetMapping("/characters/{name}", produces = [MediaType.APPLICATION_JSON_VALUE])
	fun character(@PathVariable name: String): String {
		val character = runBlocking { reports.character(name) }
			?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "no crew member $name")
		return ReportStreamService.STREAM_JSON.encodeToString(Character.serializer(), character)
	}

	/**
	 * The item catalog from the shared Mongo cache (no game read): the whole
	 * catalog, or one `code` / one `type`. The front joins it with the bank.
	 */
	@GetMapping("/items")
	fun items(
		@RequestParam(required = false) code: String?,
		@RequestParam(required = false) type: String?,
	): List<Item> = runBlocking { reports.items(code, type) }

	@GetMapping("/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
	fun stream(): SseEmitter = runBlocking { streams.subscribe() }

	@GetMapping("/bank")
	fun bank(): BankReportView = runBlocking { reports.bank() }

	@GetMapping("/merchant-items")
	fun merchantItems(
		@RequestParam(required = false) code: String?,
		@RequestParam(required = false) npc: String?,
		@RequestParam(required = false) currency: String?,
		@RequestParam(defaultValue = "1") page: Int,
		@RequestParam(defaultValue = "100") size: Int,
	): MerchantItemsView = runBlocking { reports.merchantItems(code, npc, currency, page, size) }

	@GetMapping("/events")
	fun events(@RequestParam(defaultValue = "100") limit: Int): WorldEventsReport =
		runBlocking { reports.events(limit) }

	@GetMapping("/errors")
	fun errors(@RequestParam(defaultValue = "100") limit: Int): List<ApiErrorView> =
		runBlocking { reports.apiErrors(limit) }

	@GetMapping("/history")
	fun history(
		@RequestParam(defaultValue = "100") limit: Int,
		@RequestParam(required = false) character: String?,
	): List<ActivityView> = runBlocking { reports.history(limit, character) }

	/**
	 * The header's allowance indicator (roadmap #24): served from the shared
	 * snapshot, with at most one coalesced upstream read per minute when
	 * nothing was ever observed. `no-store`: the age label must never come
	 * from a cache.
	 */
	@GetMapping("/rate-limit")
	fun rateLimit(): ResponseEntity<RateLimitView> = ResponseEntity.ok()
		.cacheControl(CacheControl.noStore())
		.body(runBlocking { reports.rateLimit() })
}
