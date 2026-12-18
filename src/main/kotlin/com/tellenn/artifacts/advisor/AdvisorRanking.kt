package com.tellenn.artifacts.advisor

/**
 * The advisor's winning rule: a clean sweep of the simulator's sample.
 *
 * Stricter than the crew's runtime ≥90% gate on purpose: a craft is only
 * recommended when it is a sure thing, and the constitution's gate is a floor,
 * not a ceiling. 30/30 is still a sample, and the report shows wins/battles so
 * it is never mistaken for proof.
 */
object WinGate {

	/** Battles per candidate: the crew's own sample size. */
	const val BATTLES = 30

	/** The advisor requires every battle won. */
	const val REQUIRED_WIN_RATE = 100.0

	fun passes(outcome: CandidateOutcome): Boolean =
		outcome.battles > 0 && outcome.winRate >= REQUIRED_WIN_RATE
}

/** The ranked search outcome: winners, or the closest loser when there is none. */
data class RankedOutcomes(
	val recommendations: List<CandidateOutcome>,
	val bestAttempt: CandidateOutcome?,
)

/**
 * Turns raw simulated outcomes into the advisor's answer list: winners only,
 * smallest set first, then the weakest winning set (lowest total item level),
 * then fastest kill, then easiest to obtain; and when nothing wins, the single
 * closest attempt.
 *
 * Weakest first is deliberate: with the whole catalog in the pool, the
 * strongest item almost always wins, so ranking by turns alone would always
 * answer with the highest-level item. The level ladder asks instead "what is
 * the cheapest thing that wins?", and turns only break ties among equals.
 */
object AdvisorRanking {

	/** The ranked list's bound: enough to compare, short enough to read. */
	const val MAX_RESULTS = 10

	fun rank(outcomes: List<CandidateOutcome>, maxResults: Int = MAX_RESULTS): RankedOutcomes {
		val recommendations = outcomes
			.filter { it.passedGate }
			.sortedWith(
				compareBy<CandidateOutcome> { it.candidate.setSize }
					.thenBy { it.candidate.items.sumOf { item -> item.item.level } }
					.thenBy { it.meanTurns }
					.thenBy { availabilityRank(it) }
					.thenBy { it.candidate.key },
			)
			.take(maxResults)
		val bestAttempt = if (recommendations.isEmpty()) {
			outcomes
				.filterNot { it.passedGate }
				.sortedWith(
					compareByDescending<CandidateOutcome> { it.winRate }
						.thenBy { it.meanTurns }
						.thenBy { it.candidate.setSize },
				)
				.firstOrNull()
		} else {
			null
		}
		return RankedOutcomes(recommendations, bestAttempt)
	}

	/** 0 when the crew can craft it all now, 1 when the bank is unknown, 2 when materials are missing. */
	private fun availabilityRank(outcome: CandidateOutcome): Int {
		val items = outcome.candidate.items
		return when {
			items.all { it.craftableNow } -> 0
			items.any { !it.availability.known } -> 1
			else -> 2
		}
	}
}
