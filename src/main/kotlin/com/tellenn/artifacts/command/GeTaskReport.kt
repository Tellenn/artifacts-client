package com.tellenn.artifacts.command

import java.time.Instant

/** Where a manual GE task is in its life: queued, running, or over. */
enum class GeTaskState {
	/** Waiting for the alchemist's next pass. */
	QUEUED,

	/** The alchemist's pass is executing it. */
	RUNNING,

	/** The GE action succeeded and the proceeds were banked. */
	DONE,

	/** It failed (API refusal, interruption, missing tile…) and was dropped. */
	FAILED,
}

/**
 * The report of one manual GE task (roadmap #10): what was asked, where it is,
 * and its outcome. Served by `POST/GET /commands/grand-exchange`; the detail
 * carries the GE's answer on success and the API's cause on failure.
 */
data class GeTaskReport(
	val id: Long,
	val command: GeCommand,
	val state: GeTaskState,
	val submittedAt: Instant,
	/** When the task ended (null while queued or running). */
	val finishedAt: Instant? = null,
	/** The transaction summary on success, or the cause of the failure. */
	val detail: String? = null,
)
