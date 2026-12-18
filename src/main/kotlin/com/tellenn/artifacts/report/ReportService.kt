package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.CharacterSnapshots
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.log.GameLog
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.pilot.RaidService
import com.tellenn.artifacts.observability.ApiErrorStore
import com.tellenn.artifacts.realtime.ActiveEventState
import com.tellenn.artifacts.realtime.WorldEventStore
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.engine.CharacterManager
import org.springframework.stereotype.Service

/**
 * The report API's read side (roadmap #6): everything the front-end
 * observes — the crew and its loops, the work queue with its locks (#4),
 * the crew's live data, the shared bank. Read-only, no game actions:
 * live character data comes from fresh free reads, everything else from
 * in-process state.
 */
@Service
class ReportService(
	private val gameApi: GameApi,
	private val bus: InterCharacterBus,
	private val manager: CharacterManager,
	private val bank: BankService,
	private val eventStore: WorldEventStore,
	private val activeEvents: ActiveEventState,
	private val apiErrorStore: ApiErrorStore,
	private val raidService: RaidService,
	private val merchant: MerchantService,
	private val catalog: CatalogCache,
	private val snapshots: CharacterSnapshots,
	private val objectiveService: ObjectiveService,
	private val allowances: RateLimitReportService,
) {

	/** The header's allowance indicator (roadmap #24): the last snapshot, its age and staleness. */
	suspend fun rateLimit(): RateLimitView = allowances.view()

	/** The crew and its loops: who runs, who idles, and what each is working toward. */
	fun status(): CrewStatus = CrewStatus(
		CharacterRoster.all.map { definition ->
			LoopStatus(
				name = definition.name,
				role = definition.role.name,
				loopRunning = manager.isRunning(definition.name),
				objective = objectiveService.objective(definition.name).label,
			)
		},
	)

	/** What every crew member is working toward right now (roadmap #23), no game reads. */
	fun objectives(): List<CharacterObjectiveView> = objectiveService.objectives()

	/**
	 * Cumulative progress of every material need: delivered units against what
	 * still stands (completed chunks included), so the front's advancement bar
	 * does not collapse to the remaining total when a chunk completes.
	 */
	fun queueProgress(): List<WorkProgressView> = bus.progress().map { need ->
		WorkProgressView(
			requester = need.requester,
			itemCode = need.itemCode,
			goal = need.goal,
			delivered = need.delivered,
			remaining = need.remaining,
			total = need.total,
			updatedAt = need.updatedAt,
		)
	}

	/** The shared work queue — chunks, locks and live progress. */
	fun queue(): List<WorkChunkView> = bus.queue().map { chunk ->
		WorkChunkView(
			id = chunk.id,
			requester = chunk.requester,
			itemCode = chunk.itemCode,
			quantity = chunk.quantity,
			goal = chunk.goal,
			banked = chunk.banked,
			carried = chunk.carried,
			state = chunk.state.name,
			claimedBy = chunk.claimedBy,
		)
	}

	/**
	 * The raid run in progress (#9), if any: the encounter the trio is
	 * driving right now, from in-process state (no game reads).
	 */
	fun raids(): RaidReportView {
		val run = raidService.encounter ?: return RaidReportView(run = null)
		return RaidReportView(
			run = RaidRunView(
				raid = run.raid.code,
				raidName = run.raid.name,
				boss = run.boss.code,
				bossName = run.boss.name,
				bossLevel = run.boss.level,
				phase = run.phase.name,
				leader = run.leader,
				participants = run.participants,
				ready = run.ready.sorted(),
				rested = run.rested.sorted(),
				fights = run.fights,
				armedAt = run.armedAt,
				target = RaidMapView(run.target.mapId, run.target.x, run.target.y),
				potions = run.potions.mapValues { (_, stack) ->
					stack.map { RaidPotionView(it.code, it.quantity) }
				},
			),
		)
	}

	/** The crew's live data — one account read for the whole roster, with a per-name fallback. */
	suspend fun characters(): List<CharacterStatus> {
		val live = gameApi.docs.account.myCharacters().associateBy { it.name }
		return CharacterRoster.all.map { definition ->
			CharacterStatus.from(definition.role, live[definition.name] ?: gameApi.docs.characters.get(definition.name))
		}
	}

	/**
	 * One crew member's full live data, or null when the roster has no such
	 * name. Reads the push stream's snapshot first (no game read when warm),
	 * then the game; same upstream `Character` shape as the SSE snapshots (#18).
	 */
	suspend fun character(name: String): Character? {
		val definition = CharacterRoster.all.firstOrNull { it.name.equals(name, ignoreCase = true) }
			?: return null
		return snapshots.get(definition.name) ?: gameApi.docs.characters.get(definition.name)
	}

	/**
	 * The item catalog (already cached in Mongo, #2), optionally filtered by
	 * code or type. Sorted by code so the front's join is deterministic.
	 */
	suspend fun items(code: String? = null, type: String? = null): List<Item> =
		catalog.items()
			.filter { (code == null || it.code == code) && (type == null || it.type == type) }
			.sortedBy { it.code }

	/** The shared bank's contents (biggest stacks first) and its gold balance. */
	suspend fun bank(): BankReportView = BankReportView(
		gold = bank.gold(),
		items = bank.contents()
			.map { (code, quantity) -> BankItemView(code, quantity) }
			.sortedByDescending { it.quantity },
	)

	/**
	 * One page of NPC item listings (#11) — what the manual merchant
	 * front-end browses before submitting a buy or sell order.
	 */
	suspend fun merchantItems(
		code: String? = null,
		npc: String? = null,
		currency: String? = null,
		page: Int = 1,
		size: Int = 100,
	): MerchantItemsView {
		val result = merchant.items(code = code, npc = npc, currency = currency, page = page, size = size)
		return MerchantItemsView(
			items = result.data.map { MerchantItemView(it.code, it.npc, it.currency, it.buyPrice, it.sellPrice) },
			total = result.total,
			page = result.page,
			size = result.size,
			pages = result.pages,
		)
	}

	/** The latest world notifications and the separately derived active-event view. */
	suspend fun events(limit: Int = 100): WorldEventsReport = WorldEventsReport(
		events = eventStore.recent(limit.coerceIn(1, MAX_EVENT_FEED_SIZE)).map { record ->
			WorldEventView(
				type = record.type,
				payload = record.payload,
				receivedAt = record.receivedAt,
			)
		},
		activeEvents = activeEvents.snapshot().map { ActiveEventView.from(it) },
	)

	/** The persisted API error log, newest first — what failed and everything known about it. */
	suspend fun apiErrors(limit: Int = 100): List<ApiErrorView> =
		apiErrorStore.recent(limit.coerceIn(1, MAX_EVENT_FEED_SIZE)).map { record ->
			ApiErrorView(
				occurredAt = record.occurredAt,
				method = record.method,
				path = record.path,
				params = record.params,
				statusCode = record.statusCode,
				errorCode = record.errorCode,
				message = record.message,
				errorData = record.errorData,
				requestBody = record.requestBody,
				responseBody = record.responseBody,
				character = record.character,
				exception = record.exception,
				stackTrace = record.stackTrace,
			)
		}

	/**
	 * The crew's activity history (#6): the `account_log` notifications the
	 * world listener stored, newest first, decoded into readable entries and
	 * optionally narrowed to one character.
	 */
	suspend fun history(limit: Int = 100, character: String? = null): List<ActivityView> {
		val wanted = limit.coerceIn(1, MAX_EVENT_FEED_SIZE)
		// Filtering happens here, so a character query reads the whole retained feed.
		val records = eventStore.recent(if (character == null) wanted else MAX_EVENT_FEED_SIZE)
		return records
			.filter { it.type == "account_log" }
			.mapNotNull { record ->
				val log = runCatching {
					GameApiHttp.DEFAULT_JSON.decodeFromString(GameLog.serializer(), record.payload)
				}.getOrNull() ?: return@mapNotNull null
				ActivityView(
					character = log.character,
					type = log.type.name.lowercase(),
					description = log.description,
					createdAt = log.createdAt,
					receivedAt = record.receivedAt,
				)
			}
			.filter { character == null || it.character == character }
			.take(wanted)
	}

	companion object {
		const val MAX_EVENT_FEED_SIZE = 500
	}
}
