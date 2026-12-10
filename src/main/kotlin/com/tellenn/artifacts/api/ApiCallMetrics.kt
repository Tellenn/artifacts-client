package com.tellenn.artifacts.api

import java.time.Duration

/**
 * Records outgoing game API call metrics (latency and rate), one record per
 * HTTP attempt. Implementations must never throw into the caller: a metrics
 * failure never fails the call it measures.
 */
fun interface ApiCallMetrics {
	fun record(method: String, route: String, outcome: String, duration: Duration)

	companion object {
		/** The no-op recorder (tests, standalone harnesses). */
		val NONE = ApiCallMetrics { _, _, _, _ -> }
	}
}
