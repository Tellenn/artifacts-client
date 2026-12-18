package com.tellenn.artifacts.services

/**
 * Rotates the alchemist's simple cooking work (roadmap #21/009): the bank can
 * pay for several recipes at once, and cooking only one of them per pass would
 * starve the others. The least-worked recipe goes first, the XP-per-second
 * ranking breaks ties, and the code makes it deterministic.
 *
 * In memory only, like the restock hysteresis: a restart starts a new rotation
 * (the piles are still in the bank, the next pass simply resumes cooking).
 */
class CookRotation {

	/** Recipe code → how many batches it has cooked since the process started. */
	private val worked = mutableMapOf<String, Int>()

	/** The next recipe to cook among [candidates], or null when there is none. */
	fun next(candidates: List<GrindCandidate>): GrindCandidate? =
		candidates.minWithOrNull(
			compareBy<GrindCandidate> { worked[it.code] ?: 0 }
				.thenByDescending { it.xpPerSecond }
				.thenBy { it.code },
		)

	/** Count one cooked batch of [code] toward the rotation. */
	fun record(code: String) {
		worked.merge(code, 1, Int::plus)
	}
}
