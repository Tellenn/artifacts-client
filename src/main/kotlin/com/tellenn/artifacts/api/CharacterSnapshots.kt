package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.character.Character
import java.time.Duration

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
 *
 * But a snapshot only ever refreshes on a **successful** action — a
 * refused one updates nothing — so a character whose position drifted
 * outside this client (manual play, another lane) can hold a frozen
 * snapshot for hours while every pass re-plans from the same lie. The
 * age-aware [get] is the safety net: a caller about to act asks with a
 * maximum age and re-fetches when the snapshot grew older — healthy
 * passes never pay for it, their actions keep the store seconds-fresh.
 */
interface CharacterSnapshots : ActionOutcomeListener {

	/** The last known snapshot of [name], or null before anything was seen. */
	fun get(name: String): Character?

	/**
	 * The last known snapshot of [name] when it is at most [maxAge] old,
	 * null when it was never seen or has grown older than that. The stale
	 * state itself is kept for other readers — this is a freshness answer,
	 * not an eviction; the caller is expected to re-fetch and [put] the
	 * result.
	 */
	fun get(name: String, maxAge: Duration): Character? = get(name)

	/** Replaces [character]'s snapshot with a whole state (never a delta). */
	fun put(character: Character)
}
