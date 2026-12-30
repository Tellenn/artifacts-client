package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.shared.CooledAction
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.InterruptReason
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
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
	fun `a pending interrupt refuses the next action and releases the gate`() = runTest {
		val interrupts = InterruptFlag()
		val gate = CharacterTimegate(Clock.systemUTC(), Duration.ofMillis(250), interrupts, "Kepo")
		var ran = false

		interrupts.request("Kepo", InterruptReason.GROUP_UP)
		assertFailsWith<PassInterrupted> { gate.execute { ran = true; cooled(Instant.now()) } }
		assertFalse(ran, "the interrupted action must never fire")
		assertNull(interrupts.reasonOf("Kepo"), "the interrupt is one-shot: consumed by the refused action")

		gate.execute { ran = true; cooled(Instant.now()) }
		assertTrue(ran, "the gate works again (the mutex was released)")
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

	@Test
	fun `a 499 cooldown rejection waits the remaining seconds and retries`() = runTest {
		val gate = CharacterTimegate(Clock.systemUTC(), Duration.ofMillis(250))
		var calls = 0
		val before = currentTime

		gate.execute {
			calls += 1
			if (calls == 1) {
				throw GameApiException(
					499,
					GameError(499, "The character is in cooldown: 2.0 seconds remaining."),
				)
			}
			cooled(Instant.now().plusSeconds(1))
		}

		assertEquals(2, calls, "the rejected action must be retried once, not failed")
		assertTrue(
			currentTime - before >= 2000,
			"expected the remaining cooldown to be waited out, got ${currentTime - before}ms",
		)
	}

	@Test
	fun `a 499 cooldown is remembered even when the retries are exhausted`() = runTest {
		val gate = CharacterTimegate(Clock.systemUTC(), Duration.ofMillis(250))
		var calls = 0

		assertFailsWith<GameApiException> {
			gate.execute {
				calls += 1
				throw GameApiException(
					499,
					GameError(499, "The character is in cooldown: 2.0 seconds remaining."),
				)
			}
		}
		assertEquals(6, calls, "the first call plus five retries")

		val before = currentTime
		gate.execute { cooled(Instant.now().plusSeconds(1)) }
		assertTrue(
			currentTime - before >= 2000,
			"the next action must still wait out the remembered cooldown, got ${currentTime - before}ms",
		)
	}

	@Test
	fun `a cooldown recorded from outside the gate delays the next action`() = runTest {
		val gate = CharacterTimegate(Clock.systemUTC(), Duration.ofMillis(250))

		gate.markReadyAt(Instant.now().plusSeconds(3))
		gate.execute { cooled(Instant.now().plusSeconds(1)) }

		assertTrue(currentTime >= 2_900, "expected the external cooldown to be waited out (±delay rounding), got ${currentTime}ms")
	}

	@Test
	fun `a standing check refuses the next action while it applies, without being consumed`() = runTest {
		val interrupts = InterruptFlag()
		val gate = CharacterTimegate(Clock.systemUTC(), Duration.ofMillis(250), interrupts, "Cloud")
		var applies = true
		interrupts.requestStanding("Cloud", InterruptReason.CREW_HELP) { applies }
		var ran = false

		assertFailsWith<PassInterrupted> { gate.execute { ran = true; cooled(Instant.now()) } }
		assertFalse(ran, "the refused action must never fire")
		assertEquals(InterruptReason.CREW_HELP, interrupts.standingReasonOf("Cloud"), "standing is not consumed")

		applies = false
		gate.execute { ran = true; cooled(Instant.now()) }
		assertTrue(ran, "the action runs once the check no longer applies")
	}

	@Test
	fun `clearing a standing check lifts the refusal`() = runTest {
		val interrupts = InterruptFlag()
		val gate = CharacterTimegate(Clock.systemUTC(), Duration.ofMillis(250), interrupts, "Cloud")
		interrupts.requestStanding("Cloud", InterruptReason.CREW_HELP) { true }
		interrupts.clearStanding("Cloud", InterruptReason.CREW_HELP)
		var ran = false

		gate.execute { ran = true; cooled(Instant.now()) }

		assertTrue(ran)
	}

	@Test
	fun `a failing standing check never blocks the action`() = runTest {
		val interrupts = InterruptFlag()
		val gate = CharacterTimegate(Clock.systemUTC(), Duration.ofMillis(250), interrupts, "Cloud")
		interrupts.requestStanding("Cloud", InterruptReason.CREW_HELP) { error("catalog down") }
		var ran = false

		gate.execute { ran = true; cooled(Instant.now()) }

		assertTrue(ran, "a broken check is treated as not applying")
	}
}
