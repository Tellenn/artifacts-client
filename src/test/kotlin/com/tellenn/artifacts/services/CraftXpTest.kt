package com.tellenn.artifacts.services

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CraftXpTest {

	// The worked examples from docs.artifactsmmo.com/concepts/skills:
	// skill level 20, level-20 recipe, no wisdom → base 450 + (20/20) × 45 = 495.
	@Test
	fun `the docs' worked example matches for every material count`() {
		assertEquals(248, CraftXp.perCraft(recipeLevel = 20, skillLevel = 20, materialUnits = 1))
		assertEquals(326, CraftXp.perCraft(recipeLevel = 20, skillLevel = 20, materialUnits = 3))
		assertEquals(621, CraftXp.perCraft(recipeLevel = 20, skillLevel = 20, materialUnits = 20))
		assertEquals(729, CraftXp.perCraft(recipeLevel = 20, skillLevel = 20, materialUnits = 30))
	}

	@Test
	fun `100 wisdom adds ten percent`() {
		assertEquals(683, CraftXp.perCraft(recipeLevel = 20, skillLevel = 20, materialUnits = 20, wisdom = 100))
	}

	@Test
	fun `more than ten skill levels above the recipe grants nothing`() {
		assertEquals(0, CraftXp.perCraft(recipeLevel = 20, skillLevel = 31, materialUnits = 20))
		assertEquals(0, CraftXp.perCraft(recipeLevel = 1, skillLevel = 12, materialUnits = 1))
	}

	@Test
	fun `up to ten levels above the recipe still grants xp, beyond that nothing`() {
		// The level penalty is 1.0 within +10 levels (the XP shrinks via the
		// recipe/skill ratio, but is never zeroed)…
		assertTrue(CraftXp.perCraft(recipeLevel = 20, skillLevel = 30, materialUnits = 20) > 0)
		// …and 0 beyond.
		assertEquals(0, CraftXp.perCraft(recipeLevel = 20, skillLevel = 31, materialUnits = 20))
	}
}
