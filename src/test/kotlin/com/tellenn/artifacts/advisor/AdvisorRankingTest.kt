package com.tellenn.artifacts.advisor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The gate and the ranking: what counts as a win and in what order winners are
 * listed.
 */
class AdvisorRankingTest {

	private val slots = listOf("weapon", "helmet", "boots", "amulet")

	private fun outcome(
		code: String,
		wins: Int,
		turns: Double = 5.0,
		setSize: Int = 1,
		craftableNow: Boolean = true,
		level: Int = 1,
	): CandidateOutcome {
		val items = (0 until setSize).map { index ->
			candidate("$code-$index", slot = slots[index], craftableNow = craftableNow, level = level)
		}
		return CandidateOutcome(LoadoutCandidate(items), battles = WinGate.BATTLES, wins = wins, meanTurns = turns)
	}

	@Test
	fun `a single loss is not a win, a clean sweep is`() {
		assertFalse(outcome("almost", wins = 29).passedGate)
		assertTrue(outcome("perfect", wins = 30).passedGate)
	}

	@Test
	fun `the smallest set ranks first`() {
		val ranked = AdvisorRanking.rank(
			listOf(
				outcome("pair", wins = 30, turns = 3.0, setSize = 2),
				outcome("single", wins = 30, turns = 9.0, setSize = 1),
			),
		)

		assertEquals("single-0@weapon", ranked.recommendations.first().candidate.key)
	}

	@Test
	fun `the weakest winning set ranks before a stronger one, even slower`() {
		val ranked = AdvisorRanking.rank(
			listOf(
				outcome("strong", wins = 30, turns = 3.0, level = 20),
				outcome("weak", wins = 30, turns = 9.0, level = 2),
			),
		)

		assertEquals("weak-0@weapon", ranked.recommendations.first().candidate.key)
	}

	@Test
	fun `the fastest kill breaks a set-size tie`() {
		val ranked = AdvisorRanking.rank(
			listOf(outcome("slow", wins = 30, turns = 9.0), outcome("fast", wins = 30, turns = 3.0)),
		)

		assertEquals(listOf("fast-0@weapon", "slow-0@weapon"), ranked.recommendations.map { it.candidate.key })
	}

	@Test
	fun `availability breaks a turns tie`() {
		val ranked = AdvisorRanking.rank(
			listOf(
				outcome("missing", wins = 30, turns = 5.0, craftableNow = false),
				outcome("ready", wins = 30, turns = 5.0, craftableNow = true),
			),
		)

		assertEquals("ready-0@weapon", ranked.recommendations.first().candidate.key)
	}

	@Test
	fun `the closest loser is the best attempt when nothing wins`() {
		val ranked = AdvisorRanking.rank(
			listOf(outcome("close", wins = 29, turns = 4.0), outcome("far", wins = 10, turns = 1.0)),
		)

		assertTrue(ranked.recommendations.isEmpty())
		assertEquals("close-0@weapon", ranked.bestAttempt?.candidate?.key)
	}

	@Test
	fun `there is no best attempt when a winner exists`() {
		val ranked = AdvisorRanking.rank(listOf(outcome("winner", wins = 30), outcome("loser", wins = 29)))

		assertNull(ranked.bestAttempt)
	}

	@Test
	fun `the ranked list is bounded`() {
		val ranked = AdvisorRanking.rank(
			(1..15).map { outcome("item$it", wins = 30) },
			maxResults = 10,
		)

		assertEquals(10, ranked.recommendations.size)
	}
}
