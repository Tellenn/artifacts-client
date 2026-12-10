package com.tellenn.artifacts.observability

import com.tellenn.artifacts.api.ApiErrorRecorder
import com.tellenn.artifacts.api.ApiErrorReport
import org.springframework.data.annotation.Id
import org.springframework.data.domain.Pageable
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.repository.MongoRepository
import java.time.Instant

/**
 * One failed game API call, persisted in the `api_errors` collection so it can
 * be diagnosed later. Never carries the token or an Authorization header; the
 * capture side drops bodies of credential-bearing paths.
 */
@Document("api_errors")
class ApiErrorRecord {
	@Id
	var id: String? = null
	var occurredAt: Instant = Instant.EPOCH
	var method: String = ""
	var path: String = ""
	var params: Map<String, String> = emptyMap()
	var statusCode: Int? = null
	var errorCode: Int? = null
	var message: String? = null
	var errorData: String? = null
	var requestBody: String? = null
	var responseBody: String? = null
	var character: String? = null
	var exception: String? = null
	var stackTrace: String? = null

	constructor()

	constructor(report: ApiErrorReport) {
		occurredAt = report.occurredAt
		method = report.method
		path = report.path
		params = report.params
		statusCode = report.statusCode
		errorCode = report.errorCode
		message = report.message
		errorData = report.errorData
		requestBody = report.requestBody
		responseBody = report.responseBody
		character = report.character
		exception = report.exception
		stackTrace = report.stackTrace
	}
}

/** The API error log's Mongo collection. */
interface ApiErrorRepository : MongoRepository<ApiErrorRecord, String> {
	fun findAllByOrderByOccurredAtDesc(pageable: Pageable): List<ApiErrorRecord>
	fun deleteAllByOccurredAtBefore(occurredAt: Instant)
}

/** The error log's boundary: the API client writes, the report API reads. */
interface ApiErrorStore : ApiErrorRecorder {
	suspend fun recent(limit: Int): List<ApiErrorRecord>
}
