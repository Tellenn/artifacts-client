package com.tellenn.artifacts.advisor

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The hard budget is what keeps the worst case bounded: a pool big enough for
 * tens of thousands of pairs still stops at the cap and says so.
 */
class AdvisorPerformanceTest {

	@Test
	fun `the loadout budget bounds the search`() = runTest {
		val slots = listOf(
			"weapon", "rune", "shield", "helmet", "body_armor", "leg_armor", "boots",
			"ring1", "ring2", "amulet", "artifact1", "artifact2", "artifact3",
		)
		val pool = slots.flatMap { slot -> (1..16).map { index -> candidate("${slot}_$index", slot = slot) } }

		val result = LoadoutSearch(stubEvaluator { 0 to 10.0 })
			.search(pool, advisorCharacter(), advisorMonster(), maxSetSize = 2, seed = 1)

		assertEquals(LoadoutSearch.MAX_LOADOUTS, result.loadoutsSimulated)
		assertEquals(LoadoutSearch.MAX_LOADOUTS, result.outcomes.size)
		assertTrue(result.truncated)
		assertEquals(pool.size, result.candidates)
	}
}
