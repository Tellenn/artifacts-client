package com.tellenn.artifacts.api

import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Cross-cutting interrupt requests, keyed by character name: the group-up
 * coordinator (#4) or a queued material request sets one, the character's
 * [CharacterTimegate] consumes it before its next action, and the pass
 * unwinds. A coordinator may also clear it when its activity starts
 * (group-up, world event) instead of letting the gate throw.
 *
 * Two flavours:
 * - [request] is **one-shot**: consumed by the refused action, the next pass
 *   runs the interrupting activity.
 * - [requestStanding] is **standing**: the gate asks its predicate before
 *   every action and refuses while it applies, without consuming it. The
 *   owning pass clears it in a finally. The fighter's mid-task crew-help
 *   guard uses it (specs/010-fighter-crew-help).
 *
 * One shared instance (a Spring bean) so the engine and the API gate agree.
 * An interrupt is **action-granular**: the running action always completes,
 * the next one never starts.
 */
class InterruptFlag {

	private val reasons = ConcurrentHashMap<String, String>()

	/** Standing requests: character → reason → predicate, asked before every action. */
	private val standing = ConcurrentHashMap<String, MutableMap<String, suspend () -> Boolean>>()

	fun request(character: String, reason: String) {
		reasons[character] = reason
	}

	/** The pending one-shot interrupt's reason for [character], or null. */
	fun reasonOf(character: String): String? = reasons[character]

	fun clear(character: String) {
		reasons.remove(character)
	}

	/** Register (or replace) a standing request for [character] under [reason]. */
	fun requestStanding(character: String, reason: String, applies: suspend () -> Boolean) {
		standing.computeIfAbsent(character) { ConcurrentHashMap() }[reason] = applies
	}

	/** Remove [character]'s standing request for [reason], if any. */
	fun clearStanding(character: String, reason: String) {
		val requests = standing[character] ?: return
		requests.remove(reason)
		if (requests.isEmpty()) standing.remove(character, requests)
	}

	/** Whether a standing request is registered for [character] under [reason] (its predicate is not evaluated). */
	fun hasStanding(character: String, reason: String): Boolean = standing[character]?.containsKey(reason) == true

	/**
	 * The first standing reason that still applies for [character], or null.
	 * A predicate that throws is logged and treated as not applying: a broken
	 * check must never block every action.
	 */
	suspend fun standingReasonOf(character: String): String? {
		val requests = standing[character] ?: return null
		for ((reason, applies) in requests) {
			val active = try {
				applies()
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				log.warn("Standing interrupt \"{}\" for {} could not be evaluated: {}", reason, character, failure.message)
				false
			}
			if (active) return reason
		}
		return null
	}

	private companion object {
		private val log = LoggerFactory.getLogger(InterruptFlag::class.java)
	}
}

/**
 * Thrown by the timegate instead of starting the next action when the
 * character has a pending interrupt. Not a failure: the engine skips its
 * retry delay and the next pass runs the interrupting activity.
 */
class PassInterrupted(
	val character: String,
	val reason: String,
) : RuntimeException("$character's pass was interrupted: $reason")
