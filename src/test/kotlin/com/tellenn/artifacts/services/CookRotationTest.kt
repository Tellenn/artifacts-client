package com.tellenn.artifacts.services

import kotlin.test.Test
import kotlin.test.assertEquals

class CookRotationTest {

	private fun candidate(code: String, xp: Int) = GrindCandidate(code, xpPerCraft = xp, secondsPerCraft = 10.0)

	@Test
	fun `the best xp per second goes first while nothing was worked`() {
		assertEquals(
			"rich_soup",
			CookRotation().next(listOf(candidate("plain_soup", 10), candidate("rich_soup", 20)))?.code,
		)
	}

	@Test
	fun `a worked recipe goes behind the others`() {
		val rotation = CookRotation()
		rotation.record("rich_soup")

		assertEquals(
			"plain_soup",
			rotation.next(listOf(candidate("plain_soup", 10), candidate("rich_soup", 20)))?.code,
			"the rich soup cooked once already: the plain one gets its turn",
		)
	}

	@Test
	fun `the rotation visits every recipe, none starves`() {
		val rotation = CookRotation()
		val candidates = listOf(candidate("plain_soup", 10), candidate("rich_soup", 20))
		val picks = (1..4).mapNotNull {
			rotation.next(candidates)?.also { pick -> rotation.record(pick.code) }?.code
		}

		assertEquals(listOf("rich_soup", "plain_soup", "rich_soup", "plain_soup"), picks)
		assertEquals(candidates.map { it.code }.toSet(), picks.toSet())
	}

	@Test
	fun `nothing payable picks nothing`() {
		assertEquals(null, CookRotation().next(emptyList()))
	}
}
