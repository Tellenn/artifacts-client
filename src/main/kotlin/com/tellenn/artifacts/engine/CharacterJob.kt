package com.tellenn.artifacts.engine

import com.tellenn.artifacts.crew.CharacterRole

/**
 * A job: what a character's control loop does when no other lane owns the
 * pass, keyed by its [CharacterRole] — the loop body the character engine
 * runs, and the ladder's floor.
 *
 * Contract v1: [pass] runs ONE complete activity cycle for the character —
 * fresh data in, ending in a clean state (emptied at the bank). The engine
 * runs passes back-to-back, so a pass must be self-contained: stateless,
 * re-runnable, safe to start over after any failure (which is also the
 * chosen fresh-start semantics — the game server is the persistence layer,
 * a restarted pass loses nothing but time). The engine owns pacing and
 * retries; a job never sleeps or loops, it just works.
 */
interface CharacterJob : PassLane {

	/** The role this job plays — the engine matches it to the roster. */
	val role: CharacterRole

	/**
	 * The label the character's objective (roadmap #23) starts with while the
	 * pass runs, before the job reports a precise one through the pass's
	 * [PassObjective]. Generic by default; each job makes it its own.
	 */
	val passLabel: String get() = "Je travaille"

	/**
	 * One complete activity pass for the character [name]. [objective] is the
	 * pass's live reporter: the job says what it is actually doing each time it
	 * picks a branch, and the last label wins until the pass ends.
	 */
	suspend fun pass(name: String, objective: PassObjective = PassObjective.NONE)

	/** A job is the ladder's floor: it always consumes the pass it runs. */
	override val kind: PassKind get() = PassKind.JOB

	override val label: String get() = passLabel

	/** Runs one [pass] and owns it — the job lane always consumes. */
	override suspend fun step(name: String, objective: PassObjective): Boolean {
		pass(name, objective)
		return true
	}
}