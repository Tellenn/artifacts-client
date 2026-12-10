package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.SimpleEffect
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
			val battle = BattleEngine.simulateRound(character, monster, random = kotlin.random.Random(seed))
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
		assertEquals("Result — Hero wins in 5 turns, 5 HP left.", battle.log[battle.log.size - 2])
		assertTrue(battle.log.last().startsWith("Loot —"))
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
		// (60 HP, initiative 50, 4 water attack, no crit, 0–3 gold, drops at
		// 1-in-rate chances: raw_chicken 2, egg 12, feather 8, golden_egg 1000).
		val thor = sampleCharacter("thor").copy(
			maxHp = 120,
			criticalStrike = 5,
			initiative = 100,
			attackEarth = 4,
		)
		val chicken = testMonster(
			hp = 60,
			level = 1,
			initiative = 50,
			attackWater = 4,
			minGold = 0,
			maxGold = 3,
			drops = listOf(
				DropRate("raw_chicken", 2, 1, 1),
				DropRate("egg", 12, 1, 1),
				DropRate("feather", 8, 1, 1),
				DropRate("golden_egg", 1000, 1, 1),
			),
		)

		val report = BattleEngine.runSimulation(thor, chicken, iterations = 100, seed = 7)

		assertEquals(100, report.battles)
		assertEquals(100, report.wins)
		assertEquals(100.0, report.winRate, 0.0)
		// Critless fights are the floor: thor needs 15 hits (turn 29) and
		// ends with 64 HP. His 5% crit only kills faster, never slower.
		assertTrue(report.sampleBattle.won)
		assertTrue(report.sampleBattle.turns in 19..29, "turns=${report.sampleBattle.turns}")
		assertTrue(report.sampleBattle.hpLeft >= 64, "hpLeft=${report.sampleBattle.hpLeft}")
		assertTrue(report.hpLeftLowest <= report.hpLeftMean)
		assertTrue(report.hpLeftMean <= report.hpLeftHighest)
		// XP is deterministic: ((1/1) × 20 + 60 × 0.04) = 22.4 → 22 per win.
		assertEquals(22.0, report.xpMean, 0.0)
		assertTrue(report.goldMean in 0.0..3.0, "goldMean=${report.goldMean}")
		// 1-in-2 raw_chicken → about half the fights loot one.
		assertTrue((report.drops["raw_chicken"] ?: 0) in 30..70, "raw_chicken=${report.drops["raw_chicken"]}")
		// The golden egg stays rare: 1-in-1000 per kill.
		assertTrue((report.drops["golden_egg"] ?: 0) <= 2, "golden_egg=${report.drops["golden_egg"]}")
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

	@Test
	fun `health potions are drunk mid-fight and flip a losing matchup`() {
		// Hero (120 HP, 4 dmg) would lose to the monster (100 HP, 6 dmg): he
		// drops below 50% HP at turn 22, dies at turn 40. With two health
		// potions he tops back up to 120 at turns 23 and 45 and wins at turn 49.
		val hero = sampleCharacter("Hero").copy(
			maxHp = 120,
			initiative = 10,
			attackEarth = 4,
			utility1Slot = "health_potion",
			utility1SlotQuantity = 2,
		)
		val monster = testMonster(hp = 100, initiative = 5, attackWater = 6)
		val potions = listOf(potion("Health Potion", "health_potion", PotionEffect.Restore(100), quantity = 2))

		val without = BattleEngine.simulateRound(hero, monster)
		assertFalse(without.won)
		assertEquals(40, without.turns)
		assertEquals(0, without.consumablesTaken)

		val battle = BattleEngine.simulateRound(hero, monster, potions)

		assertTrue(battle.won)
		assertEquals(49, battle.turns)
		assertEquals(108, battle.hpLeft)
		assertEquals(2, battle.consumablesTaken)
		assertEquals("Turn 23 — Hero drinks a Health Potion: +66 HP → 120/120 HP", battle.log[23 - 1])
		assertEquals("Turn 45 — Hero drinks a Health Potion: +66 HP → 120/120 HP", battle.log[46 - 1])
	}

	@Test
	fun `a batch of potion-backed battles counts every potion drunk`() = runTest {
		val hero = sampleCharacter("Hero").copy(maxHp = 120, initiative = 10, attackEarth = 4)
		val monster = testMonster(hp = 100, initiative = 5, attackWater = 6)
		val potions = listOf(potion("Health Potion", "health_potion", PotionEffect.Restore(100), quantity = 2))

		val report = BattleEngine.runSimulation(hero, monster, potions, iterations = 100, seed = 7)

		assertEquals(100, report.wins)
		assertEquals(200, report.consumablesTaken)
	}

	@Test
	fun `a boost potion is drunk at fight start and boosts damage for the fight`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 100)
		// 112 HP: the unboosted 100 fire attack cannot one-shot it — the boost must apply.
		val monster = testMonster(hp = 112, initiative = 0)
		val potions = listOf(potion("Fire Boost Potion", "fire_boost_potion", PotionEffect.BoostDamage(Element.FIRE, 12)))

		val battle = BattleEngine.simulateRound(hero, monster, potions)

		assertTrue(battle.won)
		assertEquals(1, battle.consumablesTaken)
		assertEquals("Fight start — Hero drinks a Fire Boost Potion: +12% fire damage for the fight.", battle.log[0])
		assertEquals("Turn 1 — Hero attacks: fire 112 → Test Monster at 0/112 HP", battle.log[1])
	}

	@Test
	fun `a resistance potion reduces the monster's elemental damage`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 95, initiative = 0, attackEarth = 0)
		val monster = testMonster(hp = 100, initiative = 10, attackWater = 100)
		val potions = listOf(potion("Water Res Potion", "water_res_potion", PotionEffect.BoostResistance(Element.WATER, 10)))

		val battle = BattleEngine.simulateRound(hero, monster, potions)

		assertEquals(1, battle.consumablesTaken)
		assertEquals("Fight start — Hero drinks a Water Res Potion: +10% water resistance for the fight.", battle.log[0])
		// round(100 × (1 − 10/100)) = 90 instead of 100.
		assertEquals("Turn 1 — Test Monster attacks: water 90 → Hero at 5/95 HP", battle.log[1])
	}

	@Test
	fun `splash restore and antipoison potions are ignored in 1v1 fights`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, attackEarth = 0)
		val monster = testMonster(hp = 100, attackWater = 0)
		val potions = listOf(
			potion(
				"Health Splash Potion", "health_splash_potion",
				PotionEffect.SplashRestore(150), PotionEffect.Antipoison(5),
			),
		)

		val battle = BattleEngine.simulateRound(hero, monster, potions)

		assertEquals(0, battle.consumablesTaken)
		assertTrue(battle.log.none { it.contains("drinks") })
	}

	@Test
	fun `potion effects are decoded from the item catalog payload`() {
		val health = Item(
			name = "Health Potion", code = "health_potion", level = 30,
			type = "utility", subtype = "potion", description = "…",
			effects = listOf(SimpleEffect("restore", 100, "Restores 100 HP …")),
			tradeable = true,
		)
		val fireBoost = Item(
			name = "Fire Boost Potion", code = "fire_boost_potion", level = 10,
			type = "utility", subtype = "potion", description = "…",
			effects = listOf(SimpleEffect("boost_dmg_fire", 12, "Add 12% fire damage …")),
			tradeable = true,
		)
		val recall = Item(
			name = "Recall Potion", code = "recall_potion", level = 5,
			type = "consumable", subtype = "potion", description = "…",
			effects = listOf(SimpleEffect("teleport", 271, "Teleports to map ID 271 …")),
			tradeable = true,
		)

		assertEquals(listOf(PotionEffect.Restore(100)), EquippedPotion.fromItem(health, 2).effects)
		assertEquals(2, EquippedPotion.fromItem(health, 2).quantity)
		assertEquals(listOf(PotionEffect.BoostDamage(Element.FIRE, 12)), EquippedPotion.fromItem(fireBoost, 1).effects)
		assertEquals(listOf(PotionEffect.Unsupported("teleport")), EquippedPotion.fromItem(recall, 1).effects)
	}

	@Test
	fun `a critical hit multiplies the post-resistance damage by one and a half`() {
		// The docs' worked example: 100 fire + 30% bonus → 130, vs 30 res → 91,
		// then a crit: round(91 × 1.5) = 137.
		val hero = sampleCharacter("Hero").copy(
			maxHp = 200,
			initiative = 10,
			attackFire = 100,
			dmg = 10,
			dmgFire = 20,
			criticalStrike = 100,
		)
		val monster = testMonster(hp = 91, resFire = 30)

		val battle = BattleEngine.simulateRound(hero, monster)

		assertTrue(battle.won)
		assertEquals("Turn 1 — Hero attacks: fire 137 (CRIT) → Test Monster at 0/91 HP", battle.log[0])
	}

	@Test
	fun `monsters can land critical hits too`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 0)
		val monster = testMonster(hp = 100, initiative = 10, attackWater = 100, criticalStrike = 100)

		val battle = BattleEngine.simulateRound(hero, monster)

		assertFalse(battle.won)
		assertEquals(0, battle.hpLeft)
		assertEquals("Turn 1 — Test Monster attacks: water 150 (CRIT) → Hero at 0/100 HP", battle.log[0])
	}

	@Test
	fun `a 50 percent crit chance crits about half the strikes`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 1000, initiative = 0)
		val rat = testMonster(hp = 1000, initiative = 10, attackWater = 4, criticalStrike = 50)

		// The fight hits the 100-turn cap: the rat strikes 50 times. Seeded,
		// so the count is stable run to run.
		val battle = BattleEngine.simulateRound(hero, rat, random = kotlin.random.Random(11))

		assertEquals(100, battle.turns)
		val crits = battle.log.count { it.contains("(CRIT)") }
		assertTrue(crits in 15..35, "expected ~25 crits out of 50 strikes, got $crits")
	}

	@Test
	fun `the crit roll is shared by every element of one action`() {
		val hero = sampleCharacter("Hero").copy(
			maxHp = 1000,
			initiative = 10,
			attackFire = 20,
			attackEarth = 20,
			criticalStrike = 50,
		)
		val monster = testMonster(hp = 10_000)

		val battle = BattleEngine.simulateRound(hero, monster, random = kotlin.random.Random(5))

		val attacks = battle.log.filter { "Hero attacks:" in it }
		assertTrue(attacks.size >= 20, "expected a long fight, got ${attacks.size} attacks")
		for (line in attacks) {
			val crits = Regex("\\(CRIT\\)").findAll(line).count()
			assertTrue(crits == 0 || crits == 2, "both elements crit together: $line")
		}
	}

	@Test
	fun `xp follows the upstream formula with the wisdom bonus`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 200, initiative = 10, attackFire = 100, level = 10)
		// (10/10 × 20 + 60 × 0.04) = 22.4 → 22 XP.
		val monster = testMonster(hp = 60, level = 10)

		val battle = BattleEngine.simulateRound(hero, monster)

		assertEquals(22, battle.xp)
		assertEquals("Loot — 22 XP, 0 gold, no drops.", battle.log.last())

		// 100 wisdom → +10% XP: 22.4 × 1.1 = 24.64 → 25 XP.
		val wise = hero.copy(wisdom = 100)
		assertEquals(25, BattleEngine.simulateRound(wise, monster).xp)
	}

	@Test
	fun `xp level penalty and monster type multiplier apply`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 200, initiative = 10, attackFire = 100)
		val monster = testMonster(hp = 60, level = 10)

		// 5+ levels above the monster → 70% XP: (10/15 × 20 + 2.4) × 0.7 ≈ 11.
		assertEquals(11, BattleEngine.simulateRound(hero.copy(level = 15), monster).xp)

		// 10+ levels above → no XP at all, but the win still counts.
		val veteran = BattleEngine.simulateRound(hero.copy(level = 20), monster)
		assertTrue(veteran.won)
		assertEquals(0, veteran.xp)

		// Elite monsters pay ×1.4: (10/10 × 20 + 2.4) × 1.4 = 31.36 → 31.
		val elite = testMonster(hp = 60, level = 10, type = MonsterType.ELITE)
		assertEquals(31, BattleEngine.simulateRound(hero.copy(level = 10), elite).xp)
	}

	@Test
	fun `gold loots within the monster's range on a win`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 100)
		val monster = testMonster(hp = 10, minGold = 0, maxGold = 3)

		val battle = BattleEngine.simulateRound(hero, monster)

		assertTrue(battle.won)
		assertTrue(battle.gold in 0..3, "gold=${battle.gold}")
	}

	@Test
	fun `drops roll one-in-rate chances scaled by prospecting`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 100)

		// rate 1 → always drops; quantity uniform in [2, 3].
		val always = BattleEngine.simulateRound(hero, testMonster(hp = 10, drops = listOf(DropRate("egg", 1, 2, 3))))
		assertEquals(1, always.drops.size)
		assertTrue(always.drops.getValue("egg") in 2..3)

		// rate 2 (a 50% chance) doubled to certainty by 1000 prospecting (+100%).
		val lucky = hero.copy(prospecting = 1000)
		val luckyBattle = BattleEngine.simulateRound(lucky, testMonster(hp = 10, drops = listOf(DropRate("egg", 2, 1, 1))))
		assertEquals(1, luckyBattle.drops.getValue("egg"))
	}

	@Test
	fun `a poisoned monster chip damage kills its opponent over time`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10)
		val monster = testMonster(hp = 1000, initiative = 0, effects = listOf(SimpleEffect("poison", 5, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertFalse(battle.won)
		assertEquals(41, battle.turns)
		assertTrue(battle.log.any { it == "Turn 2 — Test Monster poisons Hero for 5 damage per turn" })
		assertTrue(battle.log.any { it == "Turn 3 — Hero suffers 5 poison damage → Hero at 95/100 HP" })
	}

	@Test
	fun `burn ticks each turn and decays by ten percent of its initial value`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 1000, initiative = 10)
		// Total attack 10, burn 100 → 10 per turn, decaying by 1 each tick.
		val monster = testMonster(hp = 1000, initiative = 0, attackFire = 10, effects = listOf(SimpleEffect("burn", 100, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertFalse(battle.won)
		assertTrue(battle.log.any { it == "Turn 2 — Test Monster's burn sears into Hero: 10 damage per turn, decreasing" })
		assertTrue(battle.log.any { it == "Turn 3 — Hero suffers 10 burn damage → Hero at 980/1000 HP" })
		assertTrue(battle.log.any { it == "Turn 5 — Hero suffers 9 burn damage → Hero at 961/1000 HP" })
	}

	@Test
	fun `healing restores percent of max HP every third played turn`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 10)
		val monster = testMonster(hp = 100, effects = listOf(SimpleEffect("healing", 10, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertTrue(battle.won)
		// After three hero hits (t1, t3, t5): 70 HP, then the heal lands at t6.
		assertTrue(battle.log.any { it == "Turn 6 — Test Monster's healing restores 10 HP → Test Monster at 80/100 HP" })
	}

	@Test
	fun `reconstitution restores all HP every N played turns`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 12)
		// Hero deals 36 per cycle, the monster heals to full every 2nd turn → cap.
		val monster = testMonster(hp = 100, effects = listOf(SimpleEffect("reconstitution", 2, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertFalse(battle.won)
		assertEquals(100, battle.turns)
		assertTrue(battle.log.any { it == "Turn 4 — Test Monster reconstitutes, back to 100/100 HP" })
	}

	@Test
	fun `lifesteal heals after a critical strike`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 1000, initiative = 0, attackEarth = 1)
		val monster = testMonster(
			hp = 100,
			initiative = 10,
			attackWater = 10,
			criticalStrike = 100,
			effects = listOf(SimpleEffect("lifesteal", 50, "…")),
		)

		val battle = BattleEngine.simulateRound(hero, monster)

		// 50% of total attack (10) = 5, but only 1 HP was missing after the hero's hit.
		assertTrue(battle.log.any { it == "Turn 3 — Test Monster's lifesteal restores 1 HP after a critical strike" })
	}

	@Test
	fun `corrupted lowers the bearer's resistance to the element it is hit with`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 100)
		val monster = testMonster(hp = 1000, effects = listOf(SimpleEffect("corrupted", 5, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertEquals("Turn 1 — Hero attacks: fire 100 → Test Monster at 900/1000 HP", battle.log[0])
		// Second hit against −5 fire res: round(100 × 1.05) = 105.
		assertEquals("Turn 3 — Hero attacks: fire 105 → Test Monster at 795/1000 HP", battle.log[2])
	}

	@Test
	fun `frenzy boosts damage after a critical strike until the end of the next turn`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 1000)
		val monster = testMonster(
			hp = 1000,
			initiative = 10,
			attackWater = 10,
			criticalStrike = 100,
			effects = listOf(SimpleEffect("frenzy", 20, "…")),
		)

		val battle = BattleEngine.simulateRound(hero, monster)

		assertTrue(battle.log.any { it == "Turn 1 — Test Monster attacks: water 15 (CRIT) → Hero at 985/1000 HP" })
		assertTrue(battle.log.any { it == "Turn 1 — Test Monster frenzies: +20% damage until end of next turn" })
		// +20% on the 10 base → 12, then the guaranteed crit → 18.
		assertTrue(battle.log.any { it == "Turn 3 — Test Monster attacks: water 18 (CRIT) → Hero at 967/1000 HP" })
	}

	@Test
	fun `berserker rage awakens below twenty five percent HP`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 1000, initiative = 10, attackFire = 26)
		val monster = testMonster(hp = 100, attackWater = 10, effects = listOf(SimpleEffect("berserker_rage", 50, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertTrue(battle.won)
		assertTrue(battle.log.any { it == "Turn 5 — Test Monster's rage awakens: +50% damage" })
		assertTrue(battle.log.any { it == "Turn 6 — Test Monster attacks: water 15 → Hero at 965/1000 HP" })
	}

	@Test
	fun `void drain siphons percent of the enemy's current HP every four turns`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10)
		val monster = testMonster(hp = 1000, effects = listOf(SimpleEffect("void_drain", 10, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertFalse(battle.won)
		assertEquals(100, battle.turns)
		// The monster's 4th played turn is global turn 8: 10% of 100 HP.
		assertTrue(battle.log.any { it == "Turn 8 — Test Monster drains 10 HP from Hero (recovers 0) → Hero at 90/100 HP" })
	}

	@Test
	fun `a barrier soaks incoming damage before HP`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 30)
		val monster = testMonster(hp = 1000, effects = listOf(SimpleEffect("barrier", 50, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertTrue(battle.log.any { it == "Fight start — Test Monster raises a 50 HP barrier." })
		assertTrue(battle.log.any { it == "Turn 1 — Hero attacks: fire 30 (barrier −30) → Test Monster at 1000/1000 HP (barrier: 20)" })
	}

	@Test
	fun `a sun shield reduces the first hit taken each turn`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 100)
		val monster = testMonster(hp = 1000, effects = listOf(SimpleEffect("sun_shield", 50, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertTrue(battle.log.any { it == "Turn 1 — Hero attacks: fire 100 (sun shield → 50) → Test Monster at 950/1000 HP" })
	}

	@Test
	fun `greed grants damage for every ten percent of max HP lost`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 1000, initiative = 10, attackFire = 11)
		val monster = testMonster(hp = 100, attackWater = 10, effects = listOf(SimpleEffect("greed", 10, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertTrue(battle.won)
		// After t1: 11% lost → one step → +10% damage: the t2 attack deals 11.
		assertTrue(battle.log.any { it == "Turn 1 — Test Monster's greed grants +10% damage" })
		assertTrue(battle.log.any { it == "Turn 2 — Test Monster attacks: water 11 → Hero at 989/1000 HP" })
		// After t3: 22% lost → a second step → +20% total: the t4 attack deals 12.
		assertTrue(battle.log.any { it == "Turn 3 — Test Monster's greed grants +10% damage" })
		assertTrue(battle.log.any { it == "Turn 4 — Test Monster attacks: water 12 → Hero at 977/1000 HP" })
	}

	@Test
	fun `an enchanted mirror reflects damage back at most once every three turns`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 20)
		val monster = testMonster(hp = 1000, effects = listOf(SimpleEffect("enchanted_mirror", 50, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		// Reflects 10 damage at turns 1, 5, 9, … — the hero dies on the 10th.
		assertFalse(battle.won)
		assertEquals(37, battle.turns)
		assertEquals(10, battle.log.count { it.contains("enchanted mirror reflects") })
		assertTrue(battle.log.any { it == "Turn 1 — Test Monster's enchanted mirror reflects 10 damage → Hero at 90/100 HP" })
	}

	@Test
	fun `a protective bubble resists a changing random element`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 100)
		val monster = testMonster(hp = 1000, effects = listOf(SimpleEffect("protective_bubble", 20, "…")))

		val battle = BattleEngine.simulateRound(hero, monster, random = kotlin.random.Random(3))

		assertTrue(battle.won)
		assertTrue(battle.log[0].startsWith("Fight start — Test Monster's protective bubble guards against"))
		// Over ~10 hero hits with the bubble re-rolled every monster turn, the
		// guarded element is fire at least once (hits 80) and misses at least once.
		assertTrue(battle.log.any { it.contains("fire 80") }, "expected at least one fire-hit resisted")
		assertTrue(battle.log.any { it.contains("fire 100 ") || it.contains("fire 100 →") }, "expected at least one unresisted fire-hit")
	}

	@Test
	fun `an antipoison potion is drunk while poisoned`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10)
		val monster = testMonster(hp = 1000, effects = listOf(SimpleEffect("poison", 5, "…")))
		val potions = listOf(potion("Antipoison Potion", "antipoison_potion", PotionEffect.Antipoison(5)))

		val battle = BattleEngine.simulateRound(hero, monster, potions)

		assertTrue(battle.log.any { it == "Turn 2 — Test Monster poisons Hero for 5 damage per turn" })
		assertTrue(battle.log.any { it == "Turn 3 — Hero drinks a Antipoison Potion: poison reduced to 0." })
		assertEquals(1, battle.consumablesTaken)
		assertTrue(battle.log.none { it.contains("poison damage") }, "the poison was cured before ticking")
	}

	@Test
	fun `known-but-unsimulated effects are ignored`() {
		val hero = sampleCharacter("Hero").copy(maxHp = 100, initiative = 10, attackFire = 100)
		val monster = testMonster(hp = 100, effects = listOf(SimpleEffect("shell", 30, "…")))

		val battle = BattleEngine.simulateRound(hero, monster)

		assertTrue(battle.won)
		assertTrue(battle.log.none { it.contains("shell") || it.contains("barrier") })
	}

	private fun potion(
		name: String,
		code: String,
		vararg effects: PotionEffect,
		quantity: Int = 1,
	): EquippedPotion = EquippedPotion(name = name, code = code, effects = effects.toList(), quantity = quantity)

	private fun testMonster(
		hp: Int = 100,
		level: Int = 1,
		type: MonsterType = MonsterType.NORMAL,
		initiative: Int = 0,
		attackFire: Int = 0,
		attackEarth: Int = 0,
		attackWater: Int = 0,
		attackAir: Int = 0,
		resFire: Int = 0,
		resEarth: Int = 0,
		resWater: Int = 0,
		resAir: Int = 0,
		criticalStrike: Int = 0,
		minGold: Int = 0,
		maxGold: Int = 0,
		drops: List<DropRate> = emptyList(),
		effects: List<SimpleEffect> = emptyList(),
	): Monster = Monster(
		name = "Test Monster",
		code = "test_monster",
		level = level,
		type = type,
		hp = hp,
		attackFire = attackFire,
		attackEarth = attackEarth,
		attackWater = attackWater,
		attackAir = attackAir,
		resFire = resFire,
		resEarth = resEarth,
		resWater = resWater,
		resAir = resAir,
		criticalStrike = criticalStrike,
		initiative = initiative,
		effects = effects,
		minGold = minGold,
		maxGold = maxGold,
		drops = drops,
	)
}
