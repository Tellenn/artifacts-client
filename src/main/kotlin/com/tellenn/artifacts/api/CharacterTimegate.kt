package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.shared.CooledAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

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

	/** Records a cooldown no gate observed (e.g. a team fight's participants). Never shortens. */
	fun markReadyAt(name: String, until: Instant) = forCharacter(name).markReadyAt(until)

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

	/**
	 * Instant from which the character's next action may run; null if it never
	 * acted. Also written from outside the gate ([markReadyAt]) when the game
	 * cools a character down behind our back, hence the atomic max-merge.
	 */
	private val nextActionAt = AtomicReference<Instant?>()

	val readyAt: Instant? get() = nextActionAt.get()

	/** Records a cooldown this gate did not observe (a team fight's participants). Never shortens. */
	fun markReadyAt(until: Instant) {
		nextActionAt.updateAndGet { current -> if (current == null || until.isAfter(current)) until else current }
	}

	suspend fun <T : CooledAction> execute(block: suspend () -> T): T = mutex.withLock {
		// A pending interrupt refuses the NEXT action: the running one always
		// completes, so no in-flight call is abandoned and no cooldown is lost.
		// The flag is one-shot: consumed here, the pass unwinds, the next pass
		// runs the interrupting activity (group-up) or the job again.
		interrupts.reasonOf(character)?.let { reason ->
			interrupts.clear(character)
			throw PassInterrupted(character, reason)
		}
		// A standing request is not consumed: it refuses every action while it
		// applies, and its owner clears it when the pass ends.
		interrupts.standingReasonOf(character)?.let { reason ->
			throw PassInterrupted(character, reason)
		}
		readyAt?.let { waitUntil(it) }
		val result = executeRetryingOnCooldown(block)
		markReadyAt(result.cooldown.expirationInstant.plus(safetyMargin))
		result
	}

	/**
	 * Runs [block], waiting out the cooldown and retrying when the game answers
	 * 499 ("character is in cooldown"): a fresh process has no memory of
	 * cooldowns started before a restart, so the first action can race one.
	 *
	 * The pending cooldown is remembered on the gate before every retry - and
	 * even when the last retry is the one that fails - so the next action on
	 * this character waits for it instead of racing it again.
	 */
	private suspend fun <T : CooledAction> executeRetryingOnCooldown(block: suspend () -> T): T {
		var attempt = 1
		while (true) {
			try {
				return block()
			} catch (failure: GameApiException) {
				if (failure.statusCode != COOLDOWN_STATUS) throw failure
				val until = clock.instant().plus((failure.remainingCooldown() ?: FALLBACK_COOLDOWN).plus(safetyMargin))
				markReadyAt(until)
				if (attempt > MAX_COOLDOWN_RETRIES) throw failure
				waitUntil(until)
				attempt += 1
			}
		}
	}

	private suspend fun waitUntil(target: Instant) {
		val wait = Duration.between(clock.instant(), target)
		if (wait.isPositive) delay(wait.toMillis())
	}

	private companion object {
		/**
		 * Retries after a 499 before the action fails. Each retry waits the
		 * cooldown the game reports, so this only bounds a cooldown that keeps
		 * being renewed by another client on the same account.
		 */
		const val MAX_COOLDOWN_RETRIES = 5
		val FALLBACK_COOLDOWN: Duration = Duration.ofSeconds(1)
	}
}
