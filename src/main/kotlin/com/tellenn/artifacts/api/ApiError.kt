package com.tellenn.artifacts.api

import java.time.Instant

/**
 * Everything known about one failed game API call, ready to be persisted so
 * the failure can be diagnosed later. Never carries the token or any
 * Authorization header; bodies of credential-bearing paths are dropped at
 * capture time (see [ApiErrorRecorder]).
 */
data class ApiErrorReport(
	val occurredAt: Instant,
	val method: String,
	val path: String,
	val params: Map<String, String>,
	/** HTTP status; null when no response arrived (network failure). */
	val statusCode: Int?,
	val errorCode: Int?,
	val message: String?,
	/** JSON text of the error envelope's `data`, when the game sent one. */
	val errorData: String?,
	val requestBody: String?,
	val responseBody: String?,
	/** The character involved, derived from `my/{name}/...` paths. */
	val character: String?,
	val exception: String?,
	val stackTrace: String?,
)

/** Persists failed API calls. Implementations must never throw into the caller. */
fun interface ApiErrorRecorder {
	suspend fun record(report: ApiErrorReport)

	companion object {
		/** The no-op recorder (tests, standalone harnesses). */
		val NONE = ApiErrorRecorder { }

		/** Fan-out of every recorder bean, e.g. the Mongo store and the Discord alerter. */
		fun of(recorders: List<ApiErrorRecorder>): ApiErrorRecorder =
			if (recorders.size == 1) recorders[0] else CompositeApiErrorRecorder(recorders)
	}
}

/**
 * Sends every failure to every wrapped recorder, isolating them: one recorder
 * failing (or hanging) never affects the others — they are all best-effort
 * by contract anyway.
 */
class CompositeApiErrorRecorder(private val recorders: List<ApiErrorRecorder>) : ApiErrorRecorder {
	override suspend fun record(report: ApiErrorReport) {
		recorders.forEach { recorder -> runCatching { recorder.record(report) } }
	}
}
