package com.tellenn.artifacts.observability

import com.tellenn.artifacts.api.ApiErrorReport
import kotlinx.coroutines.test.runTest
import org.mockito.Answers
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class MongoApiErrorStoreTest {

	private val report = ApiErrorReport(
		occurredAt = Instant.parse("2026-12-07T12:00:00Z"),
		method = "POST",
		path = "my/Kepo/action/move",
		params = mapOf("x" to "1"),
		statusCode = 422,
		errorCode = 422,
		message = "invalid payload",
		errorData = null,
		requestBody = """{"x":1}""",
		responseBody = """{"error":{"code":422}}""",
		character = "Kepo",
		exception = null,
		stackTrace = null,
	)

	@Test
	fun `record persists the report and prunes past retention`() = runTest {
		val repository = mock(ApiErrorRepository::class.java) { invocation ->
			if (invocation.method.name == "save") invocation.getArgument<ApiErrorRecord>(0)
			else Answers.RETURNS_DEFAULTS.answer(invocation)
		}
		val store = MongoApiErrorStore(repository)

		store.record(report)

		val captor = ArgumentCaptor.forClass(ApiErrorRecord::class.java)
		verify(repository).save(captor.capture() ?: ApiErrorRecord())
		assertEquals(report.occurredAt, captor.value.occurredAt)
		assertEquals("my/Kepo/action/move", captor.value.path)
		assertEquals(422, captor.value.statusCode)
		assertEquals("Kepo", captor.value.character)
		assertEquals(report.requestBody, captor.value.requestBody)
		verify(repository).deleteAllByOccurredAtBefore(
			report.occurredAt.minus(Duration.ofDays(90)),
		)
	}

	@Test
	fun `record increments the Prometheus counter with method and status tags`() = runTest {
		val repository = mock(ApiErrorRepository::class.java) { invocation ->
			if (invocation.method.name == "save") invocation.getArgument<ApiErrorRecord>(0)
			else Answers.RETURNS_DEFAULTS.answer(invocation)
		}
		val registry = SimpleMeterRegistry()
		val store = MongoApiErrorStore(repository, registry)

		store.record(report)
		store.record(report.copy(statusCode = null, method = "GET"))

		val ok = registry.get("artifacts.client.api.errors").tags("method", "POST", "status", "422").counter()
		assertEquals(1.0, ok!!.count())
		val network = registry.get("artifacts.client.api.errors").tags("method", "GET", "status", "network").counter()
		assertEquals(1.0, network!!.count(), "no response is tagged 'network'")
	}

	@Test
	fun `a repository failure never escapes record`() = runTest {
		val repository = mock(ApiErrorRepository::class.java)
		doThrow(RuntimeException("mongo down")).`when`(repository)
			.save(any(ApiErrorRecord::class.java) ?: ApiErrorRecord())

		MongoApiErrorStore(repository).record(report)

		verify(repository).save(any(ApiErrorRecord::class.java) ?: ApiErrorRecord())
	}

	@Test
	fun `recent requests the latest N records from the repository`() = runTest {
		val repository = mock(ApiErrorRepository::class.java)
		val newest = ApiErrorRecord(report)
		doReturn(listOf(newest)).`when`(repository).findAllByOrderByOccurredAtDesc(
			any(Pageable::class.java) ?: PageRequest.of(0, 1),
		)
		val store = MongoApiErrorStore(repository)

		assertEquals(listOf(newest), store.recent(25))

		val captor = ArgumentCaptor.forClass(Pageable::class.java)
		verify(repository).findAllByOrderByOccurredAtDesc(captor.capture() ?: PageRequest.of(0, 1))
		assertEquals(PageRequest.of(0, 25), captor.value)
	}
}
