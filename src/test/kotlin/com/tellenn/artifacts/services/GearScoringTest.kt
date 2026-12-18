package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The combat score's arithmetic: resistance scales damage, and critical strike
 * is an expected-damage multiplier, never a flat stat.
 */
class GearScoringTest {

	private val wolf = Monster(
		name = "Wolf",
		code = "wolf",
		level = 15,
		type = MonsterType.NORMAL,
		hp = 400,
		attackFire = 0,
		attackEarth = 0,
		attackWater = 12,
		attackAir = 12,
		resFire = 0,
		resEarth = -10,
		resWater = 10,
		resAir = 10,
		criticalStrike = 50,
		initiative = 125,
		minGold = 0,
		maxGold = 8,
		drops = emptyList(),
	)

	@Test
	fun `crit multiplies the damage instead of adding to it`() {
		// The live wolf case: earth is a weakness, air is resisted.
		val dagger = item("iron_dagger", effect("attack_air", 17), effect("critical_strike", 35))
		val sword = item("iron_sword", effect("attack_earth", 24), effect("critical_strike", 5))

		assertEquals(18, GearScoring.combatAgainst(dagger, wolf), "15 air damage × 1.175 crit")
		assertEquals(27, GearScoring.combatAgainst(sword, wolf), "26 earth damage × 1.025 crit")
		assertTrue(
			GearScoring.combatAgainst(sword, wolf) > GearScoring.combatAgainst(dagger, wolf),
			"the simulator wins every fight with the sword and none with the dagger",
		)
	}

	@Test
	fun `crit is a multiplier, not a flat bonus`() {
		val plain = item("plain_sword", effect("attack_fire", 100))
		val critty = item("critty_sword", effect("attack_fire", 100), effect("critical_strike", 50))

		assertEquals(100, GearScoring.combatAgainst(plain, wolf))
		assertEquals(125, GearScoring.combatAgainst(critty, wolf), "50% crit at ×1.5 is +25% damage, not +50")
	}

	@Test
	fun `crit alone adds no damage`() {
		val charm = item("crit_charm", effect("critical_strike", 35))

		assertEquals(0, GearScoring.combatAgainst(charm, wolf), "a crit on zero damage is still zero")
	}

	private fun item(code: String, vararg effects: SimpleEffect) = Item(
		name = code.replace('_', ' '),
		code = code,
		level = 1,
		type = "weapon",
		subtype = "",
		description = "A scripted item.",
		tradeable = true,
		effects = effects.toList(),
	)

	private fun effect(code: String, value: Int) = SimpleEffect(code, value, "Scripted.")
}
