package com.tellenn.artifacts.pilot

import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * The kinds of activity a character objective can come from (roadmap #23), in
 * resolution priority order: the declaration order IS the priority, the first
 * one wins. [MANUAL], [RAID], [EVENT] and [JOB] are published by the lanes that
 * steer a character; [WORK] is resolved from the bus's chunk lock, [ERROR] is
 * the last failure and [IDLE] is the fallback when nothing is running.
 */
enum class ObjectiveKind {
	/** A running manual order (#12). */
	MANUAL,

	/** A locked work chunk (#4). */
	WORK,

	/** An armed raid run (#9). */
	RAID,

	/** A served world event (#5). */
	EVENT,

	/** The job's current pass (or the endgame / group-up step replacing it). */
	JOB,

	/**
	 * The last pass failed: its precise cause replaces the idle fallback
	 * until the character publishes another objective.
	 */
	ERROR,

	/** Nothing is running. */
	IDLE,
}

/** One published objective: what a character is doing, and since when. */
data class TrackedObjective(
	val kind: ObjectiveKind,
	val label: String,
	val updatedAt: Instant,
)

/**
 * The live objective labels (roadmap #23): the seam through which the lanes
 * that steer a character publish what it is doing, one entry per character and
 * [ObjectiveKind], cleared when the activity ends so a stale label never
 * lingers. **Derived, not stored** — in-memory only, rebuilt with the loops
 * after a restart; [com.tellenn.artifacts.report.ObjectiveService] resolves the
 * winner by priority at read time.
 *
 * [ObjectiveKind.ERROR] is a fallback, not a lane: publishing any other kind
 * drops it, so a failure's cause shows only while the character has nothing
 * newer to show (typically the retry wait after a failed pass).
 */
@Service
class ObjectiveTracker {

	/** The clock, overridable in tests. */
	internal var clock: Clock = Clock.systemUTC()

	private val entries = ConcurrentHashMap<String, ConcurrentHashMap<ObjectiveKind, TrackedObjective>>()

	/** Record that [character] is doing something of [kind], labelled [label]. */
	fun publish(character: String, kind: ObjectiveKind, label: String) {
		val byKind = entries.computeIfAbsent(character) { ConcurrentHashMap() }
		if (kind != ObjectiveKind.ERROR) byKind.remove(ObjectiveKind.ERROR)
		byKind[kind] = TrackedObjective(kind, label, clock.instant())
	}

	/** The activity of [kind] is over for [character]: its label must not linger. */
	fun clear(character: String, kind: ObjectiveKind) {
		entries[character]?.remove(kind)
	}

	/** The highest-priority objective published for [character], if any. */
	fun resolve(character: String): TrackedObjective? =
		entries[character]?.values?.minByOrNull { it.kind.ordinal }
}
