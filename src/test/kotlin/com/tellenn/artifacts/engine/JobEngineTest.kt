package com.tellenn.artifacts.engine

import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.GameError
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JobEngineTest {

	/** A job that counts passes and optionally controls how each one ends. */
	private class FakeJob(
		override val role: CharacterRole,
		private val behavior: suspend (attempt: Int) -> Unit = { awaitCancellation() },
	) : CharacterJob {
		val passes = AtomicInteger()

		override suspend fun pass(name: String, objective: PassObjective) {
			behavior(passes.incrementAndGet())
		}
	}

	/** A shared lane that counts steps and controls how each one ends. */
	private class FakeLane(
		override val kind: PassKind,
		override val label: String? = null,
		private val behavior: suspend (attempt: Int) -> Boolean = { false },
	) : PassLane {
		val steps = AtomicInteger()

		override suspend fun step(name: String, objective: PassObjective): Boolean =
			behavior(steps.incrementAndGet())
	}

	@Test
	fun `startAll runs a loop for every roster character whose role has a job — and only those`() {
		val manager = CharacterManager()
		val miner = FakeJob(CharacterRole.MINER)
		val woodworker = FakeJob(CharacterRole.WOODWORKER)
		val engine = JobEngine(manager, jobs = listOf(miner, woodworker))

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
		val engine = JobEngine(CharacterManager(), jobs = listOf(job))

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals(3, job.passes.get(), "pass 1 fails, pass 2 succeeds, pass 3 stops the loop")
		assertEquals(600_000L, currentTime, "the retry must wait exactly the 10-minute delay (virtual time)")
	}

	@Test
	fun `a 499 pass failure retries after the cooldown, not the 10-minute delay`() = runTest {
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			when (attempt) {
				1 -> throw GameApiException(499, GameError(499, "The character is in cooldown: 3.0 seconds remaining."))
				2 -> Unit // succeed; the loop comes around
				else -> throw CancellationException("stop")
			}
		}
		val engine = JobEngine(CharacterManager(), jobs = listOf(job))

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals(3, job.passes.get())
		assertEquals(4_000L, currentTime, "the 3s cooldown plus 1s of slack, not the 10-minute delay")
	}

	@Test
	fun `a shared lane pre-empts the job pass when it owns the pass`() = runTest {
		val job = FakeJob(CharacterRole.MINER) { awaitCancellation() }
		val endgame = FakeLane(PassKind.ENDGAME) { attempt ->
			if (attempt == 1) true else throw CancellationException("stop")
		}
		val engine = JobEngine(CharacterManager(), sharedLanes = listOf(endgame), jobs = listOf(job))

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals(0, job.passes.get(), "the job never ran while the endgame lane owned the pass")
		assertEquals(2, endgame.steps.get(), "each pass re-evaluates the ladder from the top")
	}

	@Test
	fun `a lane that does not consume the pass falls through to the job`() = runTest {
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			if (attempt == 1) Unit else throw CancellationException("stop")
		}
		val manual = FakeLane(PassKind.MANUAL) { false } // nothing queued, every step declines
		val engine = JobEngine(CharacterManager(), sharedLanes = listOf(manual), jobs = listOf(job))

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals(2, job.passes.get(), "the declining lane never owns the pass: every pass runs the job (the second one stops the loop)")
		assertEquals(2, manual.steps.get(), "the lane was asked once per pass, and its decline fell through")
	}

	@Test
	fun `a pass records its kind, character and outcome`() = runTest {
		val registry = SimpleMeterRegistry()
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			if (attempt == 1) Unit else throw CancellationException("stop")
		}
		val manager = CharacterManager()
		val engine = JobEngine(manager, jobs = listOf(job), metrics = ArtifactsClientMetrics(registry))
		try {
			launch { engine.loop(CharacterRoster.TELLENN, job) }
			advanceUntilIdle()

			val timer = registry.get("artifacts.client.pass.duration")
				.tag("character", "Tellenn").tag("kind", "job").tag("outcome", "done").timer()
			assertEquals(1, timer.count())
		} finally {
			manager.close()
		}
	}

	@Test
	fun `a failed pass is recorded as failed, an interrupt as interrupted`() = runTest {
		val registry = SimpleMeterRegistry()
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			when (attempt) {
				1 -> throw IllegalStateException("game hiccup")
				2 -> throw PassInterrupted("Tellenn", InterruptReason.GROUP_UP)
				else -> throw CancellationException("stop")
			}
		}
		val manager = CharacterManager()
		val engine = JobEngine(manager, jobs = listOf(job), metrics = ArtifactsClientMetrics(registry))
		try {
			launch { engine.loop(CharacterRoster.TELLENN, job) }
			advanceUntilIdle()

			assertEquals(1, registry.get("artifacts.client.pass.duration").tag("outcome", "failed").timer().count())
			assertEquals(1, registry.get("artifacts.client.pass.duration").tag("outcome", "interrupted").timer().count())
		} finally {
			manager.close()
		}
	}

	@Test
	fun `an interrupted pass costs no retry delay`() = runTest {
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			when (attempt) {
				1 -> throw PassInterrupted("Tellenn", InterruptReason.GROUP_UP)
				2 -> Unit
				else -> throw CancellationException("stop")
			}
		}
		val engine = JobEngine(CharacterManager(), jobs = listOf(job))

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals(3, job.passes.get())
		assertEquals(0L, currentTime, "an interrupt is not a failure: the next pass starts immediately")
	}

	@Test
	fun `an interrupt repeating without progress backs off instead of spinning`() = runTest {
		val job = FakeJob(CharacterRole.MINER) { throw PassInterrupted("Tellenn", InterruptReason.MATERIAL_REQUEST) }
		val engine = JobEngine(CharacterManager(), jobs = listOf(job))
		engine.interruptGrace = 2
		engine.interruptBackoff = 2.seconds
		engine.interruptBackoffMax = 8.seconds

		// The loop never ends here: backgroundScope cancels it at the test's end.
		backgroundScope.launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceTimeBy(14_000)
		runCurrent()

		// Two free interrupts, then waits of 2s, 4s and 8s: 6 passes by t=14s.
		// An unthrottled loop would have run thousands of passes (and of API calls).
		assertEquals(6, job.passes.get())
	}

	@Test
	fun `a pass that makes progress resets the interrupt backoff`() = runTest {
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			when (attempt) {
				1, 2, 3 -> throw PassInterrupted("Tellenn", InterruptReason.MATERIAL_REQUEST) // the third waits 2s
				4 -> Unit // progress: the streak resets
				5 -> throw PassInterrupted("Tellenn", InterruptReason.MATERIAL_REQUEST) // free again
				else -> throw CancellationException("stop")
			}
		}
		val engine = JobEngine(CharacterManager(), jobs = listOf(job))
		engine.interruptGrace = 2
		engine.interruptBackoff = 2.seconds
		engine.interruptBackoffMax = 8.seconds

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals(6, job.passes.get())
		assertEquals(2_000L, currentTime, "only the third interrupt waited; after progress the next one is free again")
	}

	@Test
	fun `a job pass publishes its objective while it runs and clears it after`() = runTest {
		val tracker = ObjectiveTracker()
		val seen = mutableListOf<String?>()
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			seen += tracker.resolve("Tellenn")?.label
			if (attempt == 1) Unit else throw CancellationException("stop")
		}
		val engine = JobEngine(CharacterManager(), jobs = listOf(job), objectives = tracker)

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals("Je travaille", seen.first(), "the label is live during the pass")
		assertNull(tracker.resolve("Tellenn"), "the label is cleared at pass end")
	}

	@Test
	fun `a failed pass shows its error instead of the idle label, and the retry clears it`() = runTest {
		val tracker = ObjectiveTracker()
		val job = FakeJob(CharacterRole.MINER) { attempt ->
			when (attempt) {
				1 -> throw GameApiException(497, GameError(497, "The character's inventory is full."))
				else -> throw CancellationException("stop")
			}
		}
		val engine = JobEngine(CharacterManager(), jobs = listOf(job), objectives = tracker)

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		runCurrent()

		val error = tracker.resolve("Tellenn")
		assertEquals(ObjectiveKind.ERROR, error?.kind, "the retry wait shows the failure, not Au repos")
		assertEquals("Erreur : HTTP 497 (497): The character's inventory is full.", error?.label)

		advanceTimeBy(600_000)
		runCurrent()

		assertNull(tracker.resolve("Tellenn"), "the retried pass replaced and cleared the error")
	}

	@Test
	fun `a job replaces its initial objective with what it actually does`() = runTest {
		val tracker = ObjectiveTracker()
		var seen: String? = null
		val job = object : CharacterJob {
			override val role: CharacterRole = CharacterRole.MINER

			override suspend fun pass(name: String, objective: PassObjective) {
				objective.say("Je fais une tâche")
				seen = tracker.resolve(name)?.label
				throw CancellationException("stop")
			}
		}
		val engine = JobEngine(CharacterManager(), jobs = listOf(job), objectives = tracker)

		launch { engine.loop(CharacterRoster.TELLENN, job) }
		advanceUntilIdle()

		assertEquals("Je fais une tâche", seen, "the job's precise label replaced the initial one")
		assertNull(tracker.resolve("Tellenn"), "the label is cleared at pass end")
	}
}