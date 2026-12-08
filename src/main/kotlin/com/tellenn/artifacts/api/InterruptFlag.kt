package com.tellenn.artifacts.api

import java.util.concurrent.ConcurrentHashMap

/**
 * Cross-cutting interrupt requests, keyed by character name: the group-up
 * coordinator (#4) or a queued material request sets one, the character's
 * [CharacterTimegate] consumes it before its next action, and the pass
 * unwinds. A coordinator may also clear it when its activity starts
 * (group-up, world event) instead of letting the gate throw.
 *
 * One shared instance (a Spring bean) so the engine and the API gate agree.
 * An interrupt is **action-granular**: the running action always completes,
 * the next one never starts.
 */
class InterruptFlag {

	private val reasons = ConcurrentHashMap<String, String>()

	fun request(character: String, reason: String) {
		reasons[character] = reason
	}

	/** The pending interrupt's reason for [character], or null. */
	fun reasonOf(character: String): String? = reasons[character]

	fun clear(character: String) {
		reasons.remove(character)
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
