package com.tellenn.artifacts.engine

/**
 * Which lane a pass ran under — the typed identity of a ladder rung, and the
 * `kind` tag of the `artifacts.client.pass.duration` metric. [wire] is the
 * exact tag value the dashboards already chart.
 */
enum class PassKind(val wire: String) {
	/** A queued manual order (GE, merchant, gather-fight-grind). */
	MANUAL("manual"),

	/** An armed raid run. */
	RAID("raid"),

	/** A served world event. */
	EVENT("event"),

	/** A live boss rendezvous. */
	GROUP_UP("group_up"),

	/** The max-level achievement push. */
	ENDGAME("endgame"),

	/** The character's own job — the ladder's floor, it always consumes the pass. */
	JOB("job"),
}