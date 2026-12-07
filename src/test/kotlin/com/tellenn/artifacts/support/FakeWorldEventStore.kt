package com.tellenn.artifacts.support

import com.tellenn.artifacts.realtime.WorldEventRecord
import com.tellenn.artifacts.realtime.WorldEventStore
import java.time.Instant

/** In-memory event-store fake shared by listener and report tests. */
class FakeWorldEventStore : WorldEventStore {

	private val records = mutableListOf<WorldEventRecord>()
	private val start = Instant.parse("2026-12-01T00:00:00Z")

	override suspend fun append(type: String, payload: String): WorldEventRecord {
		val record = WorldEventRecord(type, payload, start.plusSeconds(records.size.toLong()))
		records += record
		return record
	}

	override suspend fun recent(limit: Int): List<WorldEventRecord> =
		records.sortedByDescending { it.receivedAt }.take(limit)

	fun all(): List<WorldEventRecord> = records.toList()
}
