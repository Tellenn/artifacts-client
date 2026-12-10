package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.character.Character

/**
 * Sees the raw text of every successful action response: those payloads carry
 * the post-action character state (`data.character`, or `data.characters` for
 * multi-character fights), which is what keeps snapshots fresh.
 */
fun interface ActionOutcomeListener {
	fun onAction(responseText: String)

	companion object {
		/** The no-op listener (tests, standalone harnesses). */
		val NONE = ActionOutcomeListener { }
	}
}

/**
 * Shared snapshots of the crew's characters, kept current by action responses.
 *
 * Reads go through [get]: a snapshot when one is known, an upstream fetch
 * otherwise. Every action outcome refreshes the affected snapshots through
 * [onAction], so a character read is one call at most per character.
 */
interface CharacterSnapshots : ActionOutcomeListener {

	/** The last known snapshot of [name], or null before anything was seen. */
	fun get(name: String): Character?

	/** Replaces [character]'s snapshot with a whole state (never a delta). */
	fun put(character: Character)
}
