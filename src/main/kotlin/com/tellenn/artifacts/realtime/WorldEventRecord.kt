package com.tellenn.artifacts.realtime

import org.springframework.data.annotation.Id
import org.springframework.data.domain.Pageable
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.repository.MongoRepository
import java.time.Instant

/**
 * One decoded websocket notification in the `world_events` collection.
 * [payload] is the JSON text of `data`, not the surrounding `{type, data}` envelope.
 */
@Document("world_events")
class WorldEventRecord {
	@Id
	var id: String? = null
	var type: String = ""
	var payload: String = ""
	var receivedAt: Instant = Instant.EPOCH

	constructor()

	constructor(type: String, payload: String, receivedAt: Instant) {
		this.type = type
		this.payload = payload
		this.receivedAt = receivedAt
	}
}

/** World notifications in the `world_events` collection. */
interface WorldEventRepository : MongoRepository<WorldEventRecord, String> {
	fun findAllByOrderByReceivedAtDesc(pageable: Pageable): List<WorldEventRecord>
	fun deleteAllByReceivedAtBefore(receivedAt: Instant)
}

/** Persistence boundary used by the listener and the report read side. */
interface WorldEventStore {
	suspend fun append(type: String, payload: String): WorldEventRecord
	suspend fun recent(limit: Int): List<WorldEventRecord>
}
