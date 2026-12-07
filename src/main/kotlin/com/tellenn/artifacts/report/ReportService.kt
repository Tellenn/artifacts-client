package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.realtime.ActiveEventState
import com.tellenn.artifacts.realtime.WorldEventStore
import com.tellenn.artifacts.services.BankService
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
) {

	/** The crew and its loops: who runs, who idles. */
	fun status(): CrewStatus = CrewStatus(
		CharacterRoster.all.map { definition ->
			LoopStatus(
				name = definition.name,
				role = definition.role.name,
				loopRunning = manager.isRunning(definition.name),
			)
		},
	)

	/** The shared work queue — chunks, locks and live progress. */
	fun queue(): List<WorkChunkView> = bus.queue().map { chunk ->
		WorkChunkView(
			id = chunk.id,
			recipient = chunk.recipient,
			requester = chunk.requester,
			itemCode = chunk.itemCode,
			quantity = chunk.quantity,
			banked = chunk.banked,
			state = chunk.state.name,
			claimedBy = chunk.claimedBy,
		)
	}

	/** The crew's live data — one fresh free read per roster member. */
	suspend fun characters(): List<CharacterStatus> = CharacterRoster.all.map { definition ->
		CharacterStatus.from(definition.role, gameApi.docs.characters.get(definition.name))
	}

	/** The shared bank's contents, biggest stacks first. */
	suspend fun bank(): List<BankItemView> = bank.contents()
		.map { (code, quantity) -> BankItemView(code, quantity) }
		.sortedByDescending { it.quantity }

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

	companion object {
		const val MAX_EVENT_FEED_SIZE = 500
	}
}
