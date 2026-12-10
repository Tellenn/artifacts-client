package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.support.sampleCharacter
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PotionResolverTest {

	private fun hero(name: String) = sampleCharacter(name = name).copy(
		maxHp = 100,
		hp = 100,
		level = 1,
		initiative = 10,
		attackAir = 10,
		criticalStrike = 0,
		threat = 0,
	)

	private fun boss(hp: Int = 500, attackAir: Int = 40) = Monster(
		name = "Test Boss",
		code = "test_boss",
		level = 1,
		type = MonsterType.NORMAL,
		hp = hp,
		attackFire = 0,
		attackEarth = 0,
		attackWater = 0,
		attackAir = attackAir,
		resFire = 0,
		resEarth = 0,
		resWater = 0,
		resAir = 0,
		criticalStrike = 0,
		initiative = 5,
		effects = emptyList(),
		minGold = 0,
		maxGold = 0,
		drops = emptyList(),
	)

	private fun potion(code: String, effect: SimpleEffect) = Item(
		name = code,
		code = code,
		level = 1,
		type = "utility",
		subtype = "",
		description = "",
		effects = listOf(effect),
		tradeable = true,
	)

	@Test
	fun `no potions are proposed when the fight already wins`() = runTest {
		val team = listOf(hero("A"), hero("B"), hero("C"))
		val bank = mapOf("health_potion" to 5)
		val catalog = mapOf("health_potion" to potion("health_potion", SimpleEffect("restore", 300, "")))

		assertNull(PotionResolver.resolve(team, boss(hp = 10), bank, catalog, seed = 7))
	}

	@Test
	fun `a losing fight is resolved with bank potions`() = runTest {
		val team = listOf(hero("A"), hero("B"))
		val bank = mapOf("health_potion" to 10)
		val catalog = mapOf("health_potion" to potion("health_potion", SimpleEffect("restore", 300, "")))

		val base = BattleEngine.runTeamSimulation(team, boss(hp = 200), iterations = 30, seed = 7)
		val resolution = PotionResolver.resolve(team, boss(hp = 200), bank, catalog, seed = 7)

		assertTrue(base.winRate < 90.0, "the fight must lose without potions, got ${base.winRate}")
		assertNotNull(resolution, "a restore potion should turn the fight around")
		assertTrue(resolution.rate >= 90.0)
		assertEquals(
			listOf("health_potion"),
			resolution.potions.values.flatten().map { it.code }.distinct(),
		)
	}

	@Test
	fun `the metric decides what a resolution optimizes`() = runTest {
		// One hero that cannot kill the boss: it survives on restore potions alone.
		val team = listOf(hero("A").copy(attackAir = 0))
		val bank = mapOf("health_potion" to 20)
		val catalog = mapOf("health_potion" to potion("health_potion", SimpleEffect("restore", 100, "")))
		val unkillable = boss(hp = 1_000_000, attackAir = 10)

		assertNull(
			PotionResolver.resolve(team, unkillable, bank, catalog, seed = 7),
			"potions never raise the win rate against an unkillable boss",
		)
		val survival = PotionResolver.resolve(
			team, unkillable, bank, catalog,
			minRate = 100.0, metric = { it.survivalRate }, seed = 7,
		)
		assertNotNull(survival, "but they do keep the hero alive")
		assertEquals(100.0, survival.rate)
	}

	@Test
	fun `no resolution when no bank potion helps`() = runTest {
		val team = listOf(hero("A"), hero("B"))
		val bank = mapOf("weak_potion" to 1)
		val catalog = mapOf("weak_potion" to potion("weak_potion", SimpleEffect("restore", 1, "")))

		assertNull(PotionResolver.resolve(team, boss(hp = 10_000, attackAir = 500), bank, catalog, seed = 7))
	}
}
