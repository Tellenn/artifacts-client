package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.StorageEffect
import com.tellenn.artifacts.support.sampleCharacter
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TeamBattleTest {

	private fun monster(
		hp: Int = 100,
		level: Int = 1,
		type: MonsterType = MonsterType.NORMAL,
		initiative: Int = 0,
		attackAir: Int = 0,
	): Monster = Monster(
		name = "Test Boss",
		code = "test_boss",
		level = level,
		type = type,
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
		initiative = initiative,
		effects = emptyList(),
		minGold = 0,
		maxGold = 0,
		drops = emptyList(),
	)

	/** A level-1 hero hitting for 10 air, 100 HP. */
	private fun hero(name: String, threat: Int = 0) = sampleCharacter(name = name).copy(
		maxHp = 100,
		hp = 100,
		level = 1,
		initiative = 10,
		attackAir = 10,
		threat = threat,
	)

	@Test
	fun `a team beats a weak monster every time`() = runTest {
		val team = listOf(hero("A"), hero("B"), hero("C"))

		val report = BattleEngine.runTeamSimulation(team, monster(hp = 10), iterations = 50, seed = 7)

		assertEquals(100.0, report.winRate)
		assertEquals(listOf("A", "B", "C"), report.teamNames)
	}

	@Test
	fun `a team of level-1 heroes loses against an overwhelming boss`() = runTest {
		val team = listOf(hero("A"), hero("B"), hero("C"))

		val report = BattleEngine.runTeamSimulation(team, monster(hp = 10_000, attackAir = 500), iterations = 20, seed = 7)

		assertEquals(0.0, report.winRate)
		assertEquals(0.0, report.survivalRate, "a wipe is never a survival")
	}

	@Test
	fun `surviving the turn cap counts as survival even without a kill`() = runTest {
		val team = listOf(hero("A"), hero("B"), hero("C"))

		// Attackless boss with effectively infinite HP: nobody dies, the boss never dies either.
		val report = BattleEngine.runTeamSimulation(team, monster(hp = 1_000_000), iterations = 10, seed = 7)

		assertEquals(0.0, report.winRate, "the boss cannot be killed in 100 turns")
		assertEquals(100.0, report.survivalRate, "but the whole team survives every battle")
		assertEquals(10, report.survivals)
	}

	@Test
	fun `the monster targets the highest threat nine times out of ten`() {
		val random = Random(42)
		val picks = (1..1000).map {
			BattleEngine.monsterTargetIndex(
				threats = listOf(100, 10, 10),
				hps = listOf(50, 10, 60),
				random = random,
			)
		}

		val highThreat = picks.count { it == 0 } / 1000.0
		assertTrue(highThreat in 0.85..0.95, "expected ~90% on the highest threat, got $highThreat")
		val lowestHp = picks.count { it == 1 } / 1000.0
		assertTrue(lowestHp in 0.05..0.15, "expected ~10% on the lowest HP, got $lowestHp")
	}

	@Test
	fun `threat ties break by lowest HP`() {
		val random = Random(1)
		repeat(100) {
			assertEquals(
				1,
				BattleEngine.monsterTargetIndex(threats = listOf(5, 5), hps = listOf(30, 10), random = random),
				"equal threat → the lowest HP is chosen",
			)
		}
	}

	@Test
	fun `a single target consumes no randomness`() {
		val untouched = Random(9)
		val expected = untouched.nextInt()
		val sameSeed = Random(9)

		assertEquals(0, BattleEngine.monsterTargetIndex(threats = listOf(1), hps = listOf(1), random = sameSeed))
		assertEquals(expected, sameSeed.nextInt(), "the random stream must be unchanged")
	}

	@Test
	fun `group XP uses the floored average level and each character's own wisdom`() {
		val boss = monster(hp = 10, level = 20)
		val team = listOf(
			hero("A").copy(level = 20, wisdom = 0),
			hero("B").copy(level = 24, wisdom = 0),
			hero("C").copy(level = 25, wisdom = 0),
		)

		val group = BattleEngine.simulateTeamRound(team, boss, Random(3))
		val soloAtAverage = BattleEngine.simulateTeamRound(
			listOf(hero("Solo").copy(level = 23, wisdom = 0)),
			boss,
			Random(3),
		)

		val groupXp = group.xpPerCharacter.values.toSet()
		assertEquals(1, groupXp.size, "same wisdom → same group XP for everyone")
		assertEquals(
			soloAtAverage.xpPerCharacter.values.single(),
			groupXp.single(),
			"floor((20+24+25)/3) = 23, the same level a solo level-23 character uses",
		)

		val wiser = listOf(hero("A").copy(level = 20, wisdom = 100), hero("B").copy(level = 26, wisdom = 0))
		val mixed = BattleEngine.simulateTeamRound(wiser, boss, Random(3))
		assertTrue(
			mixed.xpPerCharacter.getValue("A") > mixed.xpPerCharacter.getValue("B"),
			"wisdom is applied per character on top of the shared group level",
		)
	}

	/** A 100-HP hero wearing the shell rune, slow enough that the boss strikes first. */
	private fun shellHero() = hero("Shell").copy(
		maxHp = 100,
		hp = 100,
		initiative = 0,
		attackAir = 0,
		criticalStrike = 0,
		effects = listOf(StorageEffect("shell", 40)),
	)

	@Test
	fun `shell activates once below 40% HP in a boss fight and grants 40% resistance`() {
		val boss = monster(hp = 10_000, type = MonsterType.BOSS, initiative = 100, attackAir = 20)

		val battle = BattleEngine.simulateTeamRound(listOf(shellHero()), boss, Random(1))

		val activation = battle.log.indexOfFirst { "shell activates" in it }
		assertTrue(activation >= 0, "shell should trigger below 40% HP:\n${battle.log.joinToString("\n")}")
		assertEquals(1, battle.log.count { "shell activates" in it }, "activates once per combat")
		val nextBossAttack = battle.log.drop(activation).first { "Test Boss attacks:" in it }
		assertTrue(
			"air 12" in nextBossAttack,
			"40% resistance turns 20 into 12: $nextBossAttack",
		)
	}

	@Test
	fun `shell stays inert outside boss fights`() {
		val normal = monster(hp = 10_000, type = MonsterType.NORMAL, initiative = 100, attackAir = 20)

		val battle = BattleEngine.simulateTeamRound(listOf(shellHero()), normal, Random(1))

		assertEquals(0, battle.log.count { "shell activates" in it })
	}

	@Test
	fun `healing aura heals injured allies for 10% max HP every two bearer turns, never the bearer`() {
		val bearer = hero("Aura").copy(
			maxHp = 300,
			hp = 300,
			initiative = 100,
			attackAir = 0,
			effects = listOf(StorageEffect("healing_aura", 10)),
		)
		val ally = hero("Ally").copy(maxHp = 190, hp = 190, initiative = 0, attackAir = 0)
		val boss = monster(hp = 100_000, initiative = 50, attackAir = 30)

		val battle = BattleEngine.simulateTeamRound(listOf(bearer, ally), boss, Random(7))

		val auraLines = battle.log.filter { "healing aura" in it }
		assertTrue(auraLines.size >= 2, "expected several aura ticks:\n${battle.log.joinToString("\n")}")
		assertTrue(auraLines.all { "Ally +19 HP" in it }, "10% of 190 max HP: $auraLines")
		assertTrue(auraLines.none { "Aura +" in it }, "never heals the caster")
	}

	@Test
	fun `team restore potions are drunk when the hero is below half HP`() {
		val potionHero = hero("Potion").copy(maxHp = 200, hp = 200, initiative = 100, attackAir = 0)
		val potion = EquippedPotion(
			name = "Health Potion",
			code = "health_potion",
			effects = listOf(PotionEffect.Restore(100)),
			quantity = 1,
		)
		val boss = monster(hp = 100_000, initiative = 50, attackAir = 60)

		val plain = BattleEngine.simulateTeamRound(listOf(potionHero), boss, Random(9))
		val potioned = BattleEngine.simulateTeamRound(
			listOf(potionHero),
			boss,
			Random(9),
			potions = mapOf("Potion" to listOf(potion)),
		)

		assertEquals(1, potioned.log.count { "drinks a Health Potion: +100 HP" in it })
		assertTrue(potioned.turns > plain.turns, "the potion extends the fight")
	}

	@Test
	fun `splash restore heals the most-wounded ally below half HP, never the drinker`() {
		val drinker = hero("Drinker").copy(maxHp = 200, hp = 200, initiative = 100, attackAir = 0)
		val ally = hero("Ally").copy(maxHp = 100, hp = 100, initiative = 0, attackAir = 0)
		val splash = EquippedPotion(
			name = "Health Splash Potion",
			code = "health_splash_potion",
			effects = listOf(PotionEffect.SplashRestore(150)),
			quantity = 2,
		)
		val boss = monster(hp = 100_000, initiative = 50, attackAir = 60)

		val battle = BattleEngine.simulateTeamRound(
			listOf(drinker, ally),
			boss,
			Random(4),
			potions = mapOf("Drinker" to listOf(splash)),
		)

		val splashLines = battle.log.filter { "drinks a Health Splash Potion" in it }
		assertEquals(2, splashLines.size, "both potions are drunk while the ally needs them:\n${battle.log.joinToString("\n")}")
		assertTrue(splashLines.all { "Ally +60 HP" in it }, "heals the wounded ally, clamped to missing HP: $splashLines")

		// Alone, a wounded drinker never uses it: the target is another character.
		val alone = hero("Solo").copy(maxHp = 200, hp = 200, initiative = 100, attackAir = 0)
		val soloBattle = BattleEngine.simulateTeamRound(
			listOf(alone),
			boss,
			Random(4),
			potions = mapOf("Solo" to listOf(splash)),
		)
		assertTrue(soloBattle.log.none { "drinks a Health Splash Potion" in it })
	}

	@Test
	fun `vampiric strike heals the lowest-HP ally for 30% of the HP damage on a crit, never the caster`() {
		val vampire = hero("Vamp").copy(
			maxHp = 500,
			hp = 500,
			initiative = 100,
			attackAir = 10,
			criticalStrike = 100,
			effects = listOf(StorageEffect("vampiric_strike", 30)),
		)
		val ally = hero("Ally").copy(maxHp = 200, hp = 200, initiative = 0, attackAir = 0)
		val boss = monster(hp = 100_000, initiative = 50, attackAir = 20)

		val battle = BattleEngine.simulateTeamRound(listOf(vampire, ally), boss, Random(3))

		val heals = battle.log.filter { "vampiric strike" in it }
		assertTrue(heals.isNotEmpty(), "expected vampiric heals:\n${battle.log.joinToString("\n")}")
		assertTrue(
			heals.all { "heals Ally for 4 HP" in it },
			"30% of the 15 HP damage a crit deals: $heals",
		)
		assertTrue(heals.none { "heals Vamp" in it }, "never heals the caster")
	}

	@Test
	fun `guard redirects half the protected ally's damage, at most three times`() {
		val tank = hero("Tank").copy(
			maxHp = 500,
			hp = 500,
			initiative = 100,
			attackAir = 0,
			effects = listOf(StorageEffect("guard", 50)),
		)
		val ally = hero("Squishy").copy(maxHp = 100, hp = 100, initiative = 0, attackAir = 0)
		val boss = monster(hp = 100_000, initiative = 50, attackAir = 20)

		val battle = BattleEngine.simulateTeamRound(listOf(tank, ally), boss, Random(5))

		assertEquals(3, battle.log.count { "guards" in it }, "guard caps at 3 activations")
		val redirects = battle.log.filter { "guard redirects" in it }
		assertTrue(redirects.isNotEmpty())
		assertTrue(
			redirects.all { "redirects 10 damage" in it },
			"50% of a 20-damage monster turn: $redirects",
		)
	}
}
