package com.tellenn.artifacts.report

import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.engine.ObjectiveKind
import com.tellenn.artifacts.engine.ObjectiveTracker
import com.tellenn.artifacts.engine.TrackedObjective
import org.springframework.stereotype.Service

/**
 * Resolves what each crew member is working toward (roadmap #23), one short
 * label per character, at read time from live state only:
 *
 *  1. a running manual order (the manual lane publishes it);
 *  2. a locked work chunk (the bus's lock: item, requester, banked and
 *     carried progress);
 *  3. an armed raid participant (the raid run publishes it);
 *  4. a world event being served (the event lane publishes it);
 *  5. the job's current pass (the job engine publishes it);
 *  6. the last failure's cause (a lane published it);
 *  7. otherwise idle.
 *
 * Nothing is persisted: the tracker is in-memory and rebuilt with the loops.
 */
@Service
class ObjectiveService(
	private val tracker: ObjectiveTracker,
	private val bus: InterCharacterBus,
) {

	/** The whole crew's objectives, in roster order (the front renders them together). */
	fun objectives(): List<CharacterObjectiveView> = CharacterRoster.all.map { objective(it.name) }

	/** One crew member's objective: the highest-priority live activity, or idle. */
	fun objective(name: String): CharacterObjectiveView {
		val work = bus.lockedBy(name)?.let { chunk ->
			TrackedObjective(
				kind = ObjectiveKind.WORK,
				label = "Je récolte ${chunk.itemCode} pour ${chunk.requester} (${chunk.secured}/${chunk.quantity})",
				updatedAt = chunk.createdAt,
			)
		}
		val best = listOfNotNull(tracker.resolve(name), work).minByOrNull { it.kind.ordinal }
		return CharacterObjectiveView(
			character = name,
			kind = (best?.kind ?: ObjectiveKind.IDLE).name,
			label = best?.label ?: IDLE_LABEL,
			updatedAt = best?.updatedAt,
		)
	}

	companion object {
		/** The label of a character with nothing running. */
		const val IDLE_LABEL = "Au repos"
	}
}
