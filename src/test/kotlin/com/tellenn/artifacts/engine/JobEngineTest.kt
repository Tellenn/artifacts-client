package com.tellenn.artifacts.engine

import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.jobs.CharacterJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JobEngineTest {

	/** A job that counts passes and optionally controls how each one ends. */
	private class FakeJob(
		override val role: CharacterRole,
		private val behavior: suspend (attempt: Int) -> Unit = { awaitCancellation() },
	) : CharacterJob {
		val passes = AtomicInteger()

		override suspend fun pass(name: String) {
			behavior(passes.incrementAndGet())
		}
	}

	@Test
	fun `startAll runs a loop for every roster character whose role has a job — and only those`() {
		val manager = CharacterManager()
		val miner = FakeJob(CharacterRole.MINER)
		val woodworker = FakeJob(CharacterRole.WOODWORKER)
		val engine = JobEngine(manager, listOf(miner, woodworker))

		try {
			engine.startAll()

			assertTrue(manager.isRunning("Tellenn"), "the miner's loop must run")
			assertTrue(manager.isRunning("Kepo"), "the woodworker's loop must run")
			listOf("Renoir", "Cloud", "Aerith").forEach { name ->
				assertFalse(manager.isRunning(name), "$name has no job and must stay idle")
			}
		} finally {
			manager.close()
		}
	}

	@Test
	fun `a failed pass is retried after the retry delay, a successful one runs the next`() = runTest {
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			when (attempt) {
				1 -> throw IllegalStateException("game hiccup")
				2 -> Unit // succeed; the loop comes around
				else -> throw CancellationException("stop") // and leaves the loop
			}
		}
		val engine = JobEngine(CharacterManager(), listOf(job))

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals(3, job.passes.get(), "pass 1 fails, pass 2 succeeds, pass 3 stops the loop")
		assertEquals(600_000L, currentTime, "the retry must wait exactly the 10-minute delay (virtual time)")
	}

	@Test
	fun `an interrupted pass costs no retry delay`() = runTest {
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			when (attempt) {
				1 -> throw PassInterrupted("Tellenn", "group-up")
				2 -> Unit
				else -> throw CancellationException("stop")
			}
		}
		val engine = JobEngine(CharacterManager(), listOf(job))

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals(3, job.passes.get())
		assertEquals(0L, currentTime, "an interrupt is not a failure: the next pass starts immediately")
	}
}
