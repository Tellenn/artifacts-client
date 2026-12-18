package com.tellenn.artifacts.command

import java.time.Instant

/** Where a manual order is in its life: queued, running, or over. */
enum class ManualTaskState {
	/** Waiting for the runner's next pass. */
	QUEUED,

	/** The runner's pass is executing it. */
	RUNNING,

	/** Materials were delegated to the crew's pool: the order waits and retries on later passes. */
	WAITING,

	/** The order succeeded (climbed, fought, sold…) and its outcome was banked. */
	DONE,

	/** It failed (API refusal, interruption, unwinnable target…) and was dropped. */
	FAILED,

	/** The front-end cancelled it while it was still queued; it never ran. */
	CANCELLED,
	;

	/** Whether the order is over (nothing more will change). */
	val isTerminal: Boolean get() = this == DONE || this == FAILED || this == CANCELLED
}

/**
 * The report of one manual order (roadmap #12): what was ordered, who runs it,
 * where it is, and its outcome. Served by the command API; the detail
 * carries the summary on success and the cause on failure.
 */
data class ManualTaskReport(
	val id: Long,
	val order: ManualOrder,
	val command: ManualCommand,
	/** The crew member the order was routed to. */
	val runner: String,
	val state: ManualTaskState,
	val submittedAt: Instant,
	/** When the order ended (null while queued or running). */
	val finishedAt: Instant? = null,
	/** The outcome summary on success, or the cause of the failure. */
	val detail: String? = null,
)
