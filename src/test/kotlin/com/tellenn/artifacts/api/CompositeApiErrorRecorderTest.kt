package com.tellenn.artifacts.api

import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * The recorder fan-out behind the game API's error capture: every recorder
 * bean sees every failure, and one recorder blowing up never reaches the
 * API call that already failed.
 */
class CompositeApiErrorRecorderTest {

	private fun report(status: Int? = 500) = ApiErrorReport(
		occurredAt = Instant.parse("2026-12-28T12:00:00Z"),
		method = "POST",
		path = "my/Tellenn/action/move",
		params = emptyMap(),
		statusCode = status,
		errorCode = status,
		message = "boom",
		errorData = null,
		requestBody = null,
		responseBody = null,
		character = "Tellenn",
		exception = null,
		stackTrace = null,
	)

	@Test
	fun `every recorder sees the report`() = runTest {
		val seen = mutableListOf<Int?>()
		val recorder = CompositeApiErrorRecorder(
			listOf(
				ApiErrorRecorder { seen += it.statusCode },
				ApiErrorRecorder { seen += it.statusCode },
			),
		)
		recorder.record(report())
		assertEquals(listOf<Int?>(500, 500), seen)
	}

	@Test
	fun `one recorder failing never affects the others`() = runTest {
		val seen = mutableListOf<Int?>()
		val recorder = CompositeApiErrorRecorder(
			listOf(
				ApiErrorRecorder { error("recorder exploded") },
				ApiErrorRecorder { seen += it.statusCode },
			),
		)
		recorder.record(report())
		assertEquals(listOf<Int?>(500), seen)
	}

	@Test
	fun `of reuses a single recorder as-is`() {
		val only = ApiErrorRecorder { }
		assertSame(only, ApiErrorRecorder.of(listOf(only)))
	}
}
