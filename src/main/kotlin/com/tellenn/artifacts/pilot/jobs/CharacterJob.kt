package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.pilot.CharacterRole

/**
 * A job: what a character's control loop does, keyed by its
 * [CharacterRole] — the loop body the character engine runs.
 *
 * Contract v1: [pass] runs ONE complete activity cycle for the character —
 * fresh data in, ending in a clean state (emptied at the bank). The engine
 * runs passes back-to-back, so a pass must be self-contained: stateless,
 * re-runnable, safe to start over after any failure (which is also the
 * chosen fresh-start semantics — the game server is the persistence layer,
 * a restarted pass loses nothing but time). The engine owns pacing and
 * retries; a job never sleeps or loops, it just works.
 */
interface CharacterJob {

	/** The role this job plays — the engine matches it to the roster. */
	val role: CharacterRole

	/**
	 * A short label of what this job's pass works on, shown as the character's
	 * objective (roadmap #23) while the pass runs. Generic by default; each job
	 * makes it precise as it can.
	 */
	val passLabel: String get() = "travail"

	/** One complete activity pass for the character [name]. */
	suspend fun pass(name: String)
}
