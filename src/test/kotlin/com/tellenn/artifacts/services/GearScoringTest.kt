package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.crew.GroupFightRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The gear scores' arithmetic: resistance scales damage, and critical strike
 * is an expected-damage multiplier, never a flat stat; the tank score weighs
 * resistances by what the monster actually swings; the rune score counts the
 * keywords the wearer's group-fight role fights for.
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

	@Test
	fun `tank scoring scales resistances by the monster's attack share`() {
		// The wolf swings water 12 and air 12: half the incoming damage is
		// water, so 20 res_water is worth 10, and res_fire is worth nothing.
		val water_wise = item("water_ward", effect("res_water", 20), effect("res_fire", 50))
		val sturdy = item("sturdy_plate", effect("hp", 30), effect("threat", 12))

		assertEquals(10, GearScoring.tankAgainst(water_wise, wolf), "20 × 12/24 water, dead fire resistance")
		assertEquals(42, GearScoring.tankAgainst(sturdy, wolf), "HP and threat at face value")
	}

	@Test
	fun `a monster that attacks nothing makes every resistance worthless`() {
		val pacifist = wolf.copy(attackWater = 0, attackAir = 0)
		val warded = item("warded_plate", effect("res_water", 99), effect("hp", 10))
		val loud = item("loud_charm", effect("threat", 7))

		assertEquals(10, GearScoring.tankAgainst(warded, pacifist), "no incoming damage, no value in resisting it")
		assertEquals(7, GearScoring.tankAgainst(loud, pacifist), "threat still draws the eye")
	}

	@Test
	fun `rune scoring counts only the keywords the role fights for`() {
		// The bank's real runes, as the item catalog spells them.
		val protection = rune("protection_rune", effect("shell", 40))
		val aura = rune("healing_aura_rune", effect("healing_aura", 10))
		val burn = rune("burn_rune", effect("burn", 20))

		assertEquals(40, GearScoring.rune(protection, GroupFightRole.TANK), "the tank's defense rune")
		assertEquals(10, GearScoring.rune(aura, GroupFightRole.TANK), "sustain keeps the strikers up")
		assertEquals(0, GearScoring.rune(burn, GroupFightRole.TANK), "offense is not the tank's job")

		assertEquals(20, GearScoring.rune(burn, GroupFightRole.STRIKER), "the striker's attack rune")
		assertEquals(10, GearScoring.rune(aura, GroupFightRole.STRIKER), "support is the runner-up, not nothing")
		assertEquals(0, GearScoring.rune(protection, GroupFightRole.STRIKER), "protection is not the striker's job")
	}

	@Test
	fun `rune scoring ignores stat effects`() {
		val enchanted = rune("stat_rune", effect("attack_fire", 30))

		assertEquals(0, GearScoring.rune(enchanted, GroupFightRole.STRIKER), "runes carry combat keywords, not stats")
	}

	private fun rune(code: String, vararg effects: SimpleEffect) = Item(
		name = code.replace('_', ' '),
		code = code,
		level = 20,
		type = "rune",
		subtype = "",
		description = "A scripted rune.",
		tradeable = true,
		effects = effects.toList(),
	)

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
