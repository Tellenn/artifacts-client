package com.tellenn.artifacts.realtime

import kotlinx.coroutines.test.runTest
import org.mockito.ArgumentCaptor
import org.mockito.Answers
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class MongoWorldEventStoreTest {

	@Test
	fun `append timestamps the record and prunes feed entries older than retention`() = runTest {
		val now = Instant.parse("2026-12-07T12:00:00Z")
		val repository = mock(WorldEventRepository::class.java) { invocation ->
			if (invocation.method.name == "save") invocation.getArgument<WorldEventRecord>(0)
			else Answers.RETURNS_DEFAULTS.answer(invocation)
		}
		val store = MongoWorldEventStore(repository, Clock.fixed(now, ZoneOffset.UTC))

		val saved = store.append("announcement", """{"message":"maintenance"}""")

		val captor = ArgumentCaptor.forClass(WorldEventRecord::class.java)
		verify(repository).save(captor.capture() ?: WorldEventRecord())
		assertEquals("announcement", captor.value.type)
		assertEquals("""{"message":"maintenance"}""", captor.value.payload)
		assertEquals(now, captor.value.receivedAt)
		assertEquals(now, saved.receivedAt)
		verify(repository).deleteAllByReceivedAtBefore(now.minus(Duration.ofDays(30)))
	}

	@Test
	fun `recent requests the latest N records from the repository`() = runTest {
		val repository = mock(WorldEventRepository::class.java)
		val newest = WorldEventRecord("version", "{}", Instant.parse("2026-12-07T12:00:00Z"))
		doReturn(listOf(newest)).`when`(repository).findAllByOrderByReceivedAtDesc(
			any(Pageable::class.java) ?: PageRequest.of(0, 1),
		)
		val store = MongoWorldEventStore(repository)

		assertEquals(listOf(newest), store.recent(25))

		val captor = ArgumentCaptor.forClass(Pageable::class.java)
		verify(repository).findAllByOrderByReceivedAtDesc(captor.capture() ?: PageRequest.of(0, 1))
		assertEquals(PageRequest.of(0, 25), captor.value)
	}
}
