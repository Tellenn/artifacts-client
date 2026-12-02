package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.shared.CooledAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Registry of one [CharacterTimegate] per character name. Each character of the
 * account paces its own actions; characters never gate each other.
 */
class CharacterTimegates(
	private val clock: Clock = Clock.systemUTC(),
	private val safetyMargin: Duration = Duration.ofMillis(250),
) {
	private val gates = ConcurrentHashMap<String, CharacterTimegate>()

	fun forCharacter(name: String): CharacterTimegate =
		gates.computeIfAbsent(name) { CharacterTimegate(clock, safetyMargin) }

	/** Currently known ready-at instant for a character (null if it never acted). For reporting. */
	fun readyAt(name: String): Instant? = gates[name]?.readyAt
}

/**
 * The per-character timegate for action APIs. Holds the character's gate while an
 * action runs, waits out any pending cooldown before issuing the next call, and
 * records the freshly returned cooldown (plus a safety margin for clock skew)
 * before releasing the gate. One action at a time per character, by design.
 */
class CharacterTimegate internal constructor(
	private val clock: Clock,
	private val safetyMargin: Duration,
) {
	private val mutex = Mutex()

	/** Instant from which the character's next action may run; null if it never acted. */
	var readyAt: Instant? = null
		private set

	suspend fun <T : CooledAction> execute(block: suspend () -> T): T = mutex.withLock {
		readyAt?.let { waitUntil(it) }
		val result = block()
		readyAt = result.cooldown.expirationInstant.plus(safetyMargin)
		result
	}

	private suspend fun waitUntil(target: Instant) {
		val wait = Duration.between(clock.instant(), target)
		if (wait.isPositive) delay(wait.toMillis())
	}
}
