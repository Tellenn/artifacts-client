package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PotionStockPlannerTest {

	private fun potion(code: String, kind: PotionKind): Potion {
		val effect = when (kind) {
			PotionKind.HEALING -> SimpleEffect("restore", 100, "Restores 100 HP.")
			PotionKind.TELEPORT -> SimpleEffect("teleport", 271, "Teleports to map ID 271.")
			PotionKind.OTHER -> SimpleEffect("boost_hp", 10, "Boosts max HP.")
		}
		return Potion(
			Item(
				name = code,
				code = code,
				level = 1,
				type = if (kind == PotionKind.TELEPORT) "consumable" else "utility",
				subtype = "potion",
				description = "A potion.",
				effects = listOf(effect),
				craft = Craft(CraftSkill.ALCHEMY, 1, listOf(SimpleItem("sunflower", 1)), 1),
				tradeable = true,
			),
			kind,
		)
	}

	@Test
	fun `targets are per kind and half is the strict trigger`() {
		assertEquals(400, PotionStockPlanner.target(PotionKind.HEALING))
		assertEquals(200, PotionStockPlanner.target(PotionKind.TELEPORT))
		assertEquals(100, PotionStockPlanner.target(PotionKind.OTHER))

		val healing = potion("health_potion", PotionKind.HEALING)
		val potions = mapOf(healing.item.code to healing)

		assertNull(
			PotionStockPlanner.next(mapOf("health_potion" to 200), potions, canCraft = { true }),
			"exactly half does not trigger",
		)
		assertNotNull(
			PotionStockPlanner.next(mapOf("health_potion" to 199), potions, canCraft = { true }),
			"one under half triggers",
		)
	}

	@Test
	fun `a started restock continues above half until the target`() {
		val boost = potion("health_boost_potion", PotionKind.OTHER)
		val potions = mapOf(boost.item.code to boost)

		assertNull(
			PotionStockPlanner.next(mapOf("health_boost_potion" to 60), potions, { true }),
			"above half with no refill in progress: nothing to do",
		)
		assertEquals(
			"health_boost_potion",
			PotionStockPlanner.next(mapOf("health_boost_potion" to 60), potions, { true }, setOf("health_boost_potion"))?.code,
			"a refill in progress runs past half",
		)
		assertNull(
			PotionStockPlanner.next(mapOf("health_boost_potion" to 100), potions, { true }, setOf("health_boost_potion")),
			"the target ends the refill",
		)
	}

	@Test
	fun `a started restock goes before a newly triggered one`() {
		val started = potion("health_boost_potion", PotionKind.OTHER)
		val fresh = potion("antidote", PotionKind.OTHER)
		val potions = mapOf(started.item.code to started, fresh.item.code to fresh)
		val stock = mapOf("health_boost_potion" to 60, "antidote" to 10)

		assertEquals(
			"health_boost_potion",
			PotionStockPlanner.next(stock, potions, { true }, setOf("health_boost_potion"))?.code,
			"the started refill finishes before a more depleted new trigger",
		)
	}

	@Test
	fun `an uncraftable potion is never planned`() {
		val elixir = potion("diabolic_elixir", PotionKind.OTHER)

		assertNull(
			PotionStockPlanner.next(emptyMap(), mapOf(elixir.item.code to elixir), canCraft = { false }),
		)
	}
}
