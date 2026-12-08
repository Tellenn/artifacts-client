package com.tellenn.artifacts.command

import java.time.Instant

/** Where a manual merchant purchase is in its life: queued, running, or over. */
enum class MerchantTaskState {
	/** Waiting for the runner's next pass. */
	QUEUED,

	/** The runner's pass is executing it. */
	RUNNING,

	/** The purchase succeeded and the items were banked. */
	DONE,

	/** It failed (API refusal, interruption, missing listing/tile…) and was dropped. */
	FAILED,
}

/**
 * The report of one manual merchant purchase (roadmap #11): what was asked,
 * where it is, and its outcome. Served by `POST/GET /commands/merchant-buy`;
 * the detail carries the purchase summary on success and the cause on
 * failure.
 */
data class MerchantTaskReport(
	val id: Long,
	val command: MerchantCommand,
	val state: MerchantTaskState,
	val submittedAt: Instant,
	/** When the task ended (null while queued or running). */
	val finishedAt: Instant? = null,
	/** The purchase summary on success, or the cause of the failure. */
	val detail: String? = null,
)
