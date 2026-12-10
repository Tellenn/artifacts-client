package com.tellenn.artifacts.engine

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * Owns the lifecycle of the per-character control loops: starts a loop for a
 * character, stops it on demand, and relaunches it afterwards.
 *
 * The "thread" of a character is a coroutine [Job] launched under a
 * [SupervisorJob], so one character crashing or being stopped never takes down
 * the others. Running loops are held in a map keyed by character name, and the
 * registered loop body is kept so a character can be relaunched without
 * re-passing it.
 *
 * Loop contract: the body should stay suspend-and-cancellable — it will observe
 * [CancellationException] at suspension points (e.g. while awaiting a game API
 * call or the character's timegate) and must not swallow that exception.
 */
class CharacterManager(
	private val scope: CoroutineScope = defaultScope(),
) : AutoCloseable {

	/** Loop bodies registered per character name — kept so relaunch needs nothing else. */
	private val loops = ConcurrentHashMap<String, suspend () -> Unit>()

	/** The running loop (the character's "thread"), keyed by character name. */
	private val jobs = ConcurrentHashMap<String, Job>()

	/**
	 * Registers the loop for the character and starts it. If the character
	 * already has a running loop it is cancelled first (fire-and-forget
	 * replacement). Returns the new job.
	 */
	fun start(name: String, loop: suspend () -> Unit): Job {
		loops[name] = loop
		return launchLoop(name)
	}

	/**
	 * Requests cancellation of the character's running loop.
	 * Returns true if there was a loop to stop.
	 */
	fun stop(name: String): Boolean {
		val job = jobs[name] ?: return false
		job.cancel()
		return true
	}

	/**
	 * Relaunches the character's registered loop, deterministically: waits for
	 * any still-running loop of that character to finish before starting the
	 * new one. Returns the new job, or null if the character was never
	 * registered via [start].
	 */
	suspend fun relaunch(name: String): Job? {
		if (!loops.containsKey(name)) return null
		jobs[name]?.cancelAndJoin()
		return launchLoop(name)
	}

	/**
	 * Requests cancellation of every running loop (endgame completion, app
	 * shutdown) and returns the names it stopped. Registered loops stay
	 * registered, so [relaunch] can bring a character back.
	 */
	fun stopAll(): Set<String> {
		val names = jobs.keys.toSet()
		names.forEach { stop(it) }
		return names
	}

	/** True if the character's loop is currently running (or finishing: cancellation is pending). */
	fun isRunning(name: String): Boolean = jobs[name]?.isActive == true

	/** Names of the characters with a live loop right now. */
	val runningCharacters: Set<String>
		get() = jobs.filterValues { it.isActive }.keys.toSet()

	/** Shuts every loop down (application stop). */
	override fun close() = scope.cancel(CancellationException("CharacterManager closed"))

	private fun launchLoop(name: String): Job {
		jobs[name]?.cancel()
		val job = scope.launch(CoroutineName(name)) { loops.getValue(name).invoke() }
		job.invokeOnCompletion { jobs.remove(name, job) }
		jobs[name] = job
		return job
	}

	companion object {
		private val log = LoggerFactory.getLogger(CharacterManager::class.java)

		/**
		 * Default scope: supervised (one character failing never cancels the others),
		 * on the default dispatcher, logging loop crashes with the character's name.
		 */
		private fun defaultScope(): CoroutineScope = CoroutineScope(
			SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { context, throwable ->
				log.error("Character loop '{}' failed: {}", context[CoroutineName]?.name, throwable.message, throwable)
			},
		)
	}
}
