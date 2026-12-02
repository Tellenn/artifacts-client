package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.shared.CooledAction
import com.tellenn.artifacts.api.model.shared.Cooldown
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CharacterTimegateTest {

	private fun cooled(expiration: Instant, totalSeconds: Int = 5): CooledAction =
		TestAction(Cooldown(totalSeconds, 0, Instant.now().toString(), expiration.toString()))

	private data class TestAction(override val cooldown: Cooldown) : CooledAction

	@Test
	fun `second action waits out the first cooldown before running`() = runTest {
		val gate = CharacterTimegate(Clock.systemUTC(), Duration.ofMillis(250))
		val order = mutableListOf<String>()

		gate.execute { order += "first"; cooled(Instant.now().plusSeconds(5)) }
		val before = currentTime
		gate.execute { order += "second"; cooled(Instant.now().plusSeconds(1)) }

		assertEquals(listOf("first", "second"), order)
		assertTrue(currentTime - before >= 5000, "expected a >=5s wait, got ${currentTime - before}ms")
	}

	@Test
	fun `parallel actions on the same character serialize`() = runTest {
		val gate = CharacterTimegate(Clock.systemUTC(), Duration.ofMillis(250))
		val events = mutableListOf<String>()

		val first = launch {
			gate.execute { events += "1-start"; val result = cooled(Instant.now().plusSeconds(2)); events += "1-end"; result }
		}
		val second = launch {
			gate.execute { events += "2-start"; val result = cooled(Instant.now().plusSeconds(1)); events += "2-end"; result }
		}

		kotlinx.coroutines.joinAll(first, second)
		assertEquals(listOf("1-start", "1-end", "2-start", "2-end"), events)
	}

	@Test
	fun `different characters never gate each other`() = runTest {
		val gates = CharacterTimegates()
		val order = mutableListOf<String>()

		val a = launch { gates.forCharacter("alpha").execute { order += "alpha"; cooled(Instant.now().plusSeconds(5)) } }
		val b = launch { gates.forCharacter("beta").execute { order += "beta"; cooled(Instant.now().plusSeconds(5)) } }

		kotlinx.coroutines.joinAll(a, b)
		assertEquals(setOf("alpha", "beta"), order.toSet())
		assertEquals(0, currentTime, "no virtual time should be spent waiting on another character's gate")
	}
}
