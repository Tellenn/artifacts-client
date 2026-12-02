package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.support.sampleCharacter
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BattleEngineTest {

	@Test
	fun `applies the upstream damage-bonus and resistance formula`() {
		// The docs' worked example: 100 base fire + 20 fire dmg + 10 global dmg
		// → elemental attack round(100 × 1.30) = 130, against 30 fire res
		// → final round(130 × 0.70) = 91.
		val character = sampleCharacter("Hero").copy(
			maxHp = 200,
			initiative = 10,
			attackFire = 100,
			dmg = 10,
			dmgFire = 20,
		)
		val monster = testMonster(hp = 91, resFire = 30)

		val battle = BattleEngine.simulateRound(character, monster)

		assertTrue(battle.won)
		assertEquals(1, battle.turns)
		assertEquals(200, battle.hpLeft)
		assertEquals("Turn 1 — Hero attacks: fire 91 → Test Monster at 0/91 HP", battle.log[0])
	}

	@Test
	fun `the higher initiative strikes first and can win the fight`() {
		val character = sampleCharacter("Hero").copy(maxHp = 100, initiative = 0)
		val monster = testMonster(hp = 100, initiative = 5, attackWater = 1000)

		val battle = BattleEngine.simulateRound(character, monster)

		assertFalse(battle.won)
		assertEquals(1, battle.turns)
		assertEquals(0, battle.hpLeft)
		assertEquals("Turn 1 — Test Monster attacks: water 1000 → Hero at 0/100 HP", battle.log[0])
	}

	@Test
	fun `tied initiative falls back to the higher HP pool`() {
		val character = sampleCharacter("Hero").copy(maxHp = 200, initiative = 0, attackFire = 100)
		val monster = testMonster(hp = 100, initiative = 0, attackFire = 10)

		val battle = BattleEngine.simulateRound(character, monster)

		// Hero's 200 HP pool beats the monster's 100: Hero strikes first and
		// one-shots it, so the monster never acts.
		assertTrue(battle.won)
		assertEquals(1, battle.turns)
		assertEquals(200, battle.hpLeft)
		assertTrue(battle.log[0].startsWith("Turn 1 — Hero attacks"))
	}

	@Test
	fun `tied initiative and tied HP pool is a random order`() {
		val character = sampleCharacter("Hero").copy(maxHp = 100, initiative = 0, attackFire = 100)
		val monster = testMonster(hp = 100, initiative = 0, attackFire = 100)

		val firstActors = (0..99).map { seed ->
			val battle = BattleEngine.simulateRound(character, monster, kotlin.random.Random(seed))
			battle.log[0].substringAfter("— ").substringBefore(" attacks")
		}

		assertTrue(firstActors.any { it == "Hero" })
		assertTrue(firstActors.any { it == "Test Monster" })
	}

	@Test
	fun `fighters alternate strikes until one drops`() {
		val character = sampleCharacter("Hero").copy(maxHp = 45, initiative = 1, attackFire = 50)
		val monster = testMonster(hp = 150, attackFire = 20)

		val battle = BattleEngine.simulateRound(character, monster)

		// Hero first: h150→100, c45→25, m100→50, c25→5, m50→0.
		assertTrue(battle.won)
		assertEquals(5, battle.turns)
		assertEquals(5, battle.hpLeft)
		assertEquals("Result — Hero wins in 5 turns, 5 HP left.", battle.log.last())
	}

	@Test
	fun `each element strikes independently`() {
		val character = sampleCharacter("Hero").copy(
			maxHp = 100,
			initiative = 10,
			attackFire = 40,
			attackWater = 60,
		)
		// Fire halved by resistance (40 → 20), water untouched (60): total 80.
		val monster = testMonster(hp = 80, resFire = 50)

		val battle = BattleEngine.simulateRound(character, monster)

		assertTrue(battle.won)
		assertEquals("Turn 1 — Hero attacks: fire 20, water 60 → Test Monster at 0/80 HP", battle.log[0])
	}

	@Test
	fun `a fight not decided within 100 turns is a loss for the character`() {
		val character = sampleCharacter("Hero").copy(maxHp = 100, attackFire = 1)
		val monster = testMonster(hp = 100, attackFire = 1)

		val battle = BattleEngine.simulateRound(character, monster)

		assertFalse(battle.won)
		assertEquals(100, battle.turns)
		// Alternating strikes over the cap: each side only lands 50 hits.
		assertEquals(50, battle.hpLeft)
		assertTrue(battle.log.last().endsWith("the fight reached the 100-turn cap."))
	}

	@Test
	fun `an attack with no damage is logged as such`() {
		val character = sampleCharacter("Hero").copy(maxHp = 100, attackFire = 0)
		val monster = testMonster(hp = 100)

		val battle = BattleEngine.simulateRound(character, monster)

		assertTrue(battle.log[0].contains("attacks: no damage"))
	}

	@Test
	fun `thor beats the chicken in every one of 100 simulated battles`() = runTest {
		// Fixtures mocked from live payloads: the thor character (120 HP,
		// initiative 100, 4 earth attack, 5% crit) and the chicken monster
		// (60 HP, initiative 50, 4 water attack, no crit).
		val thor = sampleCharacter("thor").copy(
			maxHp = 120,
			criticalStrike = 5, // not rolled yet — no crits in engine v1
			initiative = 100,
			attackEarth = 4,
		)
		val chicken = testMonster(hp = 60, initiative = 50, attackWater = 4)

		val report = BattleEngine.runSimulation(thor, chicken, iterations = 100, seed = 7)

		assertEquals(100, report.battles)
		assertEquals(100, report.wins)
		assertEquals(100.0, report.winRate, 0.0)
		// Deterministic in v1: thor strikes first, needs 15 hits (60/4, his
		// 15th attack is turn 29) and takes 14 × 4 = 56 damage → 64 HP left.
		assertEquals(64, report.hpLeftLowest)
		assertEquals(64.0, report.hpLeftMean, 0.0)
		assertEquals(64, report.hpLeftHighest)
		assertEquals(29, report.sampleBattle.turns)
		assertEquals(64, report.sampleBattle.hpLeft)
		assertTrue(report.sampleBattle.log.last().endsWith("wins in 29 turns, 64 HP left."))
	}

	@Test
	fun `runSimulation reports progress at each tenth of the batch`() = runTest {
		val thor = sampleCharacter("thor").copy(maxHp = 120, initiative = 100, attackEarth = 4)
		val chicken = testMonster(hp = 60, initiative = 50, attackWater = 4)

		val progress = mutableListOf<Int>()
		BattleEngine.runSimulation(thor, chicken, iterations = 100, seed = 7) { completed, _ ->
			progress += completed
		}

		// Fires once per decile, each with the exact battle count; order follows
		// completion, so compare sorted.
		assertEquals((10..100 step 10).toList(), progress.sorted())
	}

	private fun testMonster(
		hp: Int = 100,
		initiative: Int = 0,
		attackFire: Int = 0,
		attackEarth: Int = 0,
		attackWater: Int = 0,
		attackAir: Int = 0,
		resFire: Int = 0,
		resEarth: Int = 0,
		resWater: Int = 0,
		resAir: Int = 0,
	): Monster = Monster(
		name = "Test Monster",
		code = "test_monster",
		level = 1,
		type = MonsterType.NORMAL,
		hp = hp,
		attackFire = attackFire,
		attackEarth = attackEarth,
		attackWater = attackWater,
		attackAir = attackAir,
		resFire = resFire,
		resEarth = resEarth,
		resWater = resWater,
		resAir = resAir,
		criticalStrike = 0,
		initiative = initiative,
		minGold = 0,
		maxGold = 0,
		drops = emptyList(),
	)
}
