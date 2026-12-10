package com.tellenn.artifacts.observability

import com.tellenn.artifacts.api.ApiErrorReport
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.Duration

/**
 * Mongo-backed API error log. Writing is best-effort by contract: a failure to
 * persist an error is logged, never thrown back into the API call that already
 * failed. Every recorded error also increments the `artifacts.client.api.errors` counter
 * (tagged method + status, "network" when no response arrived) exposed to
 * Prometheus through the actuator. Pruning is lazy (on write) with a retention
 * long enough to fix reported issues later.
 */
@Service
class MongoApiErrorStore(
	private val repository: ApiErrorRepository,
	private val meterRegistry: MeterRegistry = SimpleMeterRegistry(),
) : ApiErrorStore {

	override suspend fun record(report: ApiErrorReport) {
		countError(report)
		withContext(Dispatchers.IO) {
			runCatching {
				repository.save(ApiErrorRecord(report))
				repository.deleteAllByOccurredAtBefore(report.occurredAt.minus(RETENTION))
			}.onFailure { log.warn("API error could not be persisted: {}", it.message) }
		}
	}

	/** One counter increment per failure, tagged with bounded-cardinality labels only. */
	private fun countError(report: ApiErrorReport) {
		Counter.builder("artifacts.client.api.errors")
			.description("Failed game API calls, by method and outcome")
			.tag("method", report.method)
			.tag("status", report.statusCode?.toString() ?: "network")
			.register(meterRegistry)
			.increment()
	}

	override suspend fun recent(limit: Int): List<ApiErrorRecord> = withContext(Dispatchers.IO) {
		repository.findAllByOrderByOccurredAtDesc(PageRequest.of(0, limit.coerceIn(1, MAX_RECENT)))
	}

	companion object {
		/** Long enough that a reported issue stays diagnosable. */
		val RETENTION: Duration = Duration.ofDays(90)
		const val MAX_RECENT = 500
		private val log = LoggerFactory.getLogger(MongoApiErrorStore::class.java)
	}
}
