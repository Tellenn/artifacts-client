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
	private val interrupts: InterruptFlag = InterruptFlag(),
) {
	private val gates = ConcurrentHashMap<String, CharacterTimegate>()

	fun forCharacter(name: String): CharacterTimegate =
		gates.computeIfAbsent(name) { CharacterTimegate(clock, safetyMargin, interrupts, name) }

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
	private val interrupts: InterruptFlag = InterruptFlag(),
	private val character: String = "",
) {
	private val mutex = Mutex()

	/** Instant from which the character's next action may run; null if it never acted. */
	var readyAt: Instant? = null
		private set

	suspend fun <T : CooledAction> execute(block: suspend () -> T): T = mutex.withLock {
		// A pending interrupt refuses the NEXT action: the running one always
		// completes, so no in-flight call is abandoned and no cooldown is lost.
		// The flag is one-shot: consumed here, the pass unwinds, the next pass
		// runs the interrupting activity (group-up) or the job again.
		interrupts.reasonOf(character)?.let { reason ->
			interrupts.clear(character)
			throw PassInterrupted(character, reason)
		}
		readyAt?.let { waitUntil(it) }
		val result = executeRetryingOnCooldown(block)
		readyAt = result.cooldown.expirationInstant.plus(safetyMargin)
		result
	}

	/**
	 * Runs [block], waiting out the cooldown and retrying when the game answers
	 * 499 ("character is in cooldown"): a fresh process has no memory of
	 * cooldowns started before a restart, so the first action can race one.
	 */
	private suspend fun <T : CooledAction> executeRetryingOnCooldown(block: suspend () -> T): T {
		var attempt = 1
		while (true) {
			try {
				return block()
			} catch (failure: GameApiException) {
				if (failure.statusCode != COOLDOWN_STATUS || attempt > MAX_COOLDOWN_RETRIES) throw failure
				waitUntil(clock.instant().plus(remainingCooldown(failure)))
				attempt += 1
			}
		}
	}

	/** The pending cooldown from the 499 message, padded like any recorded cooldown. */
	private fun remainingCooldown(failure: GameApiException): Duration {
		val seconds = SECONDS_RE.find(failure.error?.message.orEmpty())
			?.groupValues?.get(1)?.toDoubleOrNull()
		return (seconds?.let { Duration.ofMillis((it * 1000).toLong()) } ?: FALLBACK_COOLDOWN)
			.plus(safetyMargin)
	}

	private suspend fun waitUntil(target: Instant) {
		val wait = Duration.between(clock.instant(), target)
		if (wait.isPositive) delay(wait.toMillis())
	}

	private companion object {
		/** The game's "character is in cooldown" status. */
		const val COOLDOWN_STATUS = 499
		const val MAX_COOLDOWN_RETRIES = 3
		val FALLBACK_COOLDOWN: Duration = Duration.ofSeconds(1)
		val SECONDS_RE = Regex("([0-9]+(?:\\.[0-9]+)?) seconds remaining")
	}
}
