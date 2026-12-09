package com.tellenn.artifacts.engine

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CharacterManagerTest {

	private fun newManager(testScheduler: kotlinx.coroutines.test.TestCoroutineScheduler): CharacterManager {
		val scope = CoroutineScope(
			SupervisorJob() +
				StandardTestDispatcher(testScheduler) +
				CoroutineExceptionHandler { _, _ -> /* crash handling is covered by isRunning assertions */ },
		)
		return CharacterManager(scope)
	}

	@Test
	fun `start runs the loop and stop cancels it`() = runTest {
		val manager = newManager(testScheduler)
		try {
			var runs = 0
			val job = manager.start("hero") { runs += 1; awaitCancellation() }

			advanceUntilIdle()
			assertTrue(manager.isRunning("hero"))
			assertEquals(1, runs)

			assertTrue(manager.stop("hero"))
			job.join()
			assertFalse(manager.isRunning("hero"))
			assertFalse(manager.stop("hero"), "a second stop should report nothing to stop")
		} finally {
			manager.close()
		}
	}

	@Test
	fun `stopAll cancels every running loop and reports their names`() = runTest {
		val manager = newManager(testScheduler)
		try {
			manager.start("hero") { awaitCancellation() }
			manager.start("sidekick") { awaitCancellation() }
			advanceUntilIdle()

			assertEquals(setOf("hero", "sidekick"), manager.stopAll())
			advanceUntilIdle()

			assertFalse(manager.isRunning("hero"))
			assertFalse(manager.isRunning("sidekick"))
			assertEquals(emptySet(), manager.stopAll(), "nothing left to stop")
		} finally {
			manager.close()
		}
	}

	@Test
	fun `relaunch restarts a stopped character from its registered loop`() = runTest {
		val manager = newManager(testScheduler)
		try {
			var runs = 0
			manager.start("hero") { runs += 1; awaitCancellation() }
			advanceUntilIdle()
			assertEquals(1, runs)

			manager.stop("hero")
			manager.relaunch("hero")
			advanceUntilIdle()

			assertTrue(manager.isRunning("hero"))
			assertEquals(2, runs, "the registered loop body should have run again")
		} finally {
			manager.close()
		}
	}

	@Test
	fun `relaunch also works after a loop crashed`() = runTest {
		val manager = newManager(testScheduler)
		try {
			var runs = 0
			var crashNextRun = true
			manager.start("hero") {
				runs += 1
				if (crashNextRun) {
					crashNextRun = false
					error("character loop crashed")
				}
				awaitCancellation()
			}
			advanceUntilIdle()
			assertFalse(manager.isRunning("hero"), "the first run should have crashed")

			manager.relaunch("hero")
			advanceUntilIdle()

			assertTrue(manager.isRunning("hero"), "the second run should survive")
			assertEquals(2, runs)
		} finally {
			manager.close()
		}
	}

	@Test
	fun `relaunch of an unknown character returns null`() = runTest {
		val manager = newManager(testScheduler)
		try {
			assertNull(manager.relaunch("ghost"))
		} finally {
			manager.close()
		}
	}

	@Test
	fun `a crashing character does not take down the others`() = runTest {
		val manager = newManager(testScheduler)
		try {
			manager.start("doomed") { error("boom") }
			manager.start("survivor") { awaitCancellation() }
			advanceUntilIdle()

			assertFalse(manager.isRunning("doomed"))
			assertTrue(manager.isRunning("survivor"))
			assertEquals(setOf("survivor"), manager.runningCharacters)
		} finally {
			manager.close()
		}
	}

	@Test
	fun `starting an already-running character replaces its loop`() = runTest {
		val manager = newManager(testScheduler)
		try {
			var firstRuns = 0
			val firstJob = manager.start("hero") { firstRuns += 1; awaitCancellation() }
			advanceUntilIdle()
			assertEquals(1, firstRuns)

			manager.start("hero") { awaitCancellation() }
			advanceUntilIdle()

			assertEquals(1, firstRuns, "the first loop must not run again after replacement")
			assertFalse(firstJob.isActive, "the first loop must be cancelled by the replacement")
			assertTrue(manager.isRunning("hero"))
		} finally {
			manager.close()
		}
	}
}
