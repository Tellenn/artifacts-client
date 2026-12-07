package com.tellenn.artifacts.realtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration

/**
 * Mongo-backed world-event feed. Pruning is deliberately lazy: every write
 * drops records older than [FEED_RETENTION], keeping the hot path to two calls.
 */
@Service
class MongoWorldEventStore(
	private val records: WorldEventRepository,
	private val clock: Clock = Clock.systemUTC(),
) : WorldEventStore {

	override suspend fun append(type: String, payload: String): WorldEventRecord = withContext(Dispatchers.IO) {
		val now = clock.instant()
		val saved = records.save(WorldEventRecord(type = type, payload = payload, receivedAt = now))
		records.deleteAllByReceivedAtBefore(now.minus(FEED_RETENTION))
		saved
	}

	override suspend fun recent(limit: Int): List<WorldEventRecord> = withContext(Dispatchers.IO) {
		records.findAllByOrderByReceivedAtDesc(PageRequest.of(0, limit.coerceIn(1, MAX_RECENT)))
	}

	companion object {
		val FEED_RETENTION: Duration = Duration.ofDays(30)
		const val MAX_RECENT = 500
	}
}
