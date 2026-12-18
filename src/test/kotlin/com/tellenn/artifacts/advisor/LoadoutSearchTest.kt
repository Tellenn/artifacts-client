package com.tellenn.artifacts.advisor

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The bounded search: what it evaluates, in what order, and when it stops.
 */
class LoadoutSearchTest {

	private val character = advisorCharacter()
	private val monster = advisorMonster()

	@Test
	fun `every single candidate is simulated`() = runTest {
		val pool = listOf(candidate("a"), candidate("b", slot = "helmet"))

		val result = LoadoutSearch(stubEvaluator()).search(pool, character, monster, maxSetSize = 2, seed = 1)

		assertEquals(2, result.loadoutsSimulated)
		assertEquals(2, result.outcomes.size)
		assertFalse(result.truncated)
	}

	@Test
	fun `sets are searched only when no single wins`() = runTest {
		val pool = listOf(candidate("a"), candidate("b", slot = "helmet"))

		val winning = LoadoutSearch(stubEvaluator { 30 to 5.0 }).search(pool, character, monster, 2, 1)
		val losing = LoadoutSearch(stubEvaluator { 10 to 5.0 }).search(pool, character, monster, 2, 1)

		assertEquals(2, winning.loadoutsSimulated, "a winning single ends the search")
		assertEquals(3, losing.loadoutsSimulated, "2 singles + the one legal pair")
	}

	@Test
	fun `a set never repeats a slot group`() = runTest {
		val pool = listOf(candidate("a"), candidate("b")) // both weapons

		val result = LoadoutSearch(stubEvaluator { 10 to 5.0 }).search(pool, character, monster, 3, 1)

		assertTrue(result.outcomes.all { it.candidate.setSize == 1 })
	}

	@Test
	fun `a set holds at most two potion stacks`() = runTest {
		val pool = listOf(candidate("p1", slot = null), candidate("p2", slot = null), candidate("p3", slot = null))

		val result = LoadoutSearch(stubEvaluator { 10 to 5.0 }).search(pool, character, monster, 3, 1)

		assertTrue(result.outcomes.none { it.candidate.setSize == 3 }, "three potion stacks exceed the utility slots")
		assertTrue(result.outcomes.any { it.candidate.setSize == 2 }, "two different potions are a legal pair")
	}

	@Test
	fun `larger sets are tried when pairs do not win`() = runTest {
		val pool = listOf(candidate("a"), candidate("b", slot = "helmet"), candidate("c", slot = "boots"))

		val result = LoadoutSearch(stubEvaluator { 10 to 5.0 }).search(pool, character, monster, 3, 1)

		// 3 singles + 3 pairs + the one triple
		assertEquals(7, result.loadoutsSimulated)
		assertEquals(1, result.outcomes.count { it.candidate.setSize == 3 })
	}

	@Test
	fun `the search stops at its loadout budget`() = runTest {
		val pool = listOf(candidate("a"), candidate("b", slot = "helmet"), candidate("c", slot = "boots"))

		val result = LoadoutSearch(stubEvaluator { 10 to 5.0 }, maxLoadouts = 5).search(pool, character, monster, 3, 1)

		assertEquals(5, result.loadoutsSimulated)
		assertTrue(result.truncated)
	}

	@Test
	fun `a candidate's seed is stable and distinct`() {
		val first = LoadoutCandidate(listOf(candidate("a")))
		val same = LoadoutCandidate(listOf(candidate("a")))
		val other = LoadoutCandidate(listOf(candidate("b", slot = "helmet")))

		assertEquals(first.seedFor(42), same.seedFor(42))
		assertNotEquals(first.seedFor(42), other.seedFor(42))
	}
}
