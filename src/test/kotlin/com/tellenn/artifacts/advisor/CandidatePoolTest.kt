package com.tellenn.artifacts.advisor

import com.tellenn.artifacts.api.model.shared.SimpleEffect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The candidate pool: what may be proposed at all (usable, not owned), where
 * multi-slot items go, how the ladder is sampled, and how availability is read
 * from the bank.
 */
class CandidatePoolTest {

	private val pool = CandidatePool()
	private val monster = advisorMonster()
	private val character = advisorCharacter()

	@Test
	fun `a recipe above the character's skill is kept but not craftable now`() {
		val tooHigh = advisorItem("high_sword", craft = craftRecipe(level = 5, materials = mapOf("copper_ore" to 1)))
		val reachable = advisorItem("sword", craft = craftRecipe(level = 1, materials = mapOf("copper_ore" to 1)))

		val candidates = pool.build(
			character.copy(weaponcraftingLevel = 1),
			monster,
			listOf(tooHigh, reachable),
			mapOf("copper_ore" to 2),
		)

		assertEquals(setOf("high_sword", "sword"), candidates.map { it.item.code }.toSet())
		assertFalse(candidates.first { it.item.code == "high_sword" }.craftableNow, "the skill is too low")
		assertTrue(candidates.first { it.item.code == "sword" }.craftableNow)
	}

	@Test
	fun `an item without a recipe is kept but never craftable`() {
		val noRecipe = advisorItem("mystery_sword")

		val candidate = pool.build(character, monster, listOf(noRecipe), emptyMap()).single()

		assertFalse(candidate.craftableNow)
		assertFalse(candidate.availability.recipeKnown)
	}

	@Test
	fun `equipment above the character's level is not proposed`() {
		val tooHigh = advisorItem("high_sword", level = 5, craft = recipe("copper_ore" to 1))

		assertTrue(pool.build(character, monster, listOf(tooHigh), emptyMap()).isEmpty())
	}

	@Test
	fun `worn and banked items are not proposed`() {
		val worn = advisorItem("worn_sword", craft = recipe("copper_ore" to 1))
		val banked = advisorItem("banked_sword", craft = recipe("copper_ore" to 1))
		val free = advisorItem("free_sword", craft = recipe("copper_ore" to 1))

		val codes = pool.build(
			character.copy(weaponSlot = "worn_sword"),
			monster,
			listOf(worn, banked, free),
			mapOf("banked_sword" to 1),
		).map { it.item.code }

		assertEquals(listOf("free_sword"), codes)
	}

	@Test
	fun `a ring takes the first empty slot`() {
		val ring = advisorItem("ring", type = "ring", craft = recipe("copper_ore" to 1))

		val candidate = pool.build(character, monster, listOf(ring), emptyMap()).single()

		assertEquals("ring1", candidate.slot)
	}

	@Test
	fun `a ring replaces the weakest worn ring`() {
		val ring = advisorItem("ring", type = "ring", craft = recipe("copper_ore" to 1))
		val weak = advisorItem("weak_ring", type = "ring", effects = listOf(attack(1)))
		val strong = advisorItem("strong_ring", type = "ring", effects = listOf(attack(50)))
		val worn = character.copy(ring1Slot = "strong_ring", ring2Slot = "weak_ring")

		val candidate = pool.build(worn, monster, listOf(ring, weak, strong), emptyMap()).single()

		assertEquals("ring2", candidate.slot)
		assertEquals("weak_ring", candidate.replaces?.code)
	}

	@Test
	fun `the ladder sample keeps both ends of a slot group`() {
		val weapons = (1..9).map { value ->
			advisorItem("weapon_$value", craft = recipe("copper_ore" to 1), effects = listOf(attack(value)))
		}

		val kept = pool.build(character, monster, weapons, emptyMap()).map { it.item.code }

		assertEquals(8, kept.size)
		assertTrue("weapon_1" in kept, "the weakest weapon survives, the ranking may prefer it")
		assertTrue("weapon_9" in kept, "the strongest weapon survives, it may be the only winner")
	}

	@Test
	fun `combat potions are candidates and food or teleports are not`() {
		val boost = advisorItem(
			"boost_potion",
			type = "utility",
			subtype = "potion",
			effects = listOf(SimpleEffect("boost_dmg_fire", 10, "Hot.")),
			craft = craftRecipe(skill = com.tellenn.artifacts.api.model.shared.CraftSkill.ALCHEMY, materials = mapOf("sunflower" to 1)),
		)
		val teleport = advisorItem(
			"teleport_potion",
			type = "consumable",
			subtype = "potion",
			effects = listOf(SimpleEffect("teleport", 5, "Somewhere.")),
			craft = craftRecipe(skill = com.tellenn.artifacts.api.model.shared.CraftSkill.ALCHEMY, materials = mapOf("sunflower" to 1)),
		)
		val food = advisorItem(
			"fish",
			type = "utility",
			effects = listOf(SimpleEffect("heal", 20, "Tasty.")),
			craft = craftRecipe(skill = com.tellenn.artifacts.api.model.shared.CraftSkill.COOKING, materials = mapOf("egg" to 1)),
		)

		val candidates = pool.build(character, monster, listOf(boost, teleport, food), emptyMap())

		assertEquals(listOf("boost_potion"), candidates.map { it.item.code })
		val potion = candidates.single()
		assertNull(potion.slot)
		assertEquals(CandidatePool.POTION_STACK, potion.quantity)
	}

	@Test
	fun `all artifacts share one slot group, so a set never holds two`() {
		val artifacts = listOf("artifact_a", "artifact_b", "artifact_c").map {
			advisorItem(it, type = "artifact", craft = recipe("copper_ore" to 1))
		}

		val candidates = pool.build(character, monster, artifacts, emptyMap())

		assertEquals(3, candidates.size, "all three are kept as options")
		assertEquals(setOf("artifact"), candidates.map { it.group }.toSet(), "one group for the three slots")
	}

	@Test
	fun `missing materials are listed from the bank`() {
		val sword = advisorItem("sword", craft = recipe("copper_ore" to 3, "ash_wood" to 1))

		val covered = pool.build(character, monster, listOf(sword), mapOf("copper_ore" to 5, "ash_wood" to 2)).single()
		val short = pool.build(character, monster, listOf(sword), mapOf("copper_ore" to 1)).single()

		assertTrue(covered.craftableNow)
		assertTrue(covered.availability.missing.isEmpty())
		assertEquals(mapOf("copper_ore" to 2, "ash_wood" to 1), short.availability.missing)
		assertFalse(short.craftableNow)
	}

	@Test
	fun `an unreadable bank leaves availability unknown`() {
		val sword = advisorItem("sword", craft = recipe("copper_ore" to 1))

		val unknown = pool.build(character, monster, listOf(sword), bank = null).single()

		assertFalse(unknown.availability.known)
		assertFalse(unknown.craftableNow)
		assertTrue(pool.build(character, monster, listOf(sword), bank = null, onlyCraftableNow = true).isEmpty())
	}

	@Test
	fun `the craftable-now filter drops uncovered items`() {
		val covered = advisorItem("covered", craft = recipe("copper_ore" to 1))
		val short = advisorItem("short", craft = recipe("iron_ore" to 1))

		val filtered = pool.build(character, monster, listOf(covered, short), mapOf("copper_ore" to 1), onlyCraftableNow = true)

		assertEquals(listOf("covered"), filtered.map { it.item.code })
	}
}
