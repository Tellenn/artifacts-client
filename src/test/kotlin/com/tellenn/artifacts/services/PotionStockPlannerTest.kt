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

	@Test
	fun `an unacquirable potion is skipped for the next servable one`() {
		val antidote = potion("antidote", PotionKind.OTHER)
		val boost = potion("health_boost_potion", PotionKind.OTHER)
		val potions = mapOf(antidote.item.code to antidote, boost.item.code to boost)
		val stock = mapOf("antidote" to 10, "health_boost_potion" to 12)

		assertEquals(
			"health_boost_potion",
			PotionStockPlanner.next(stock, potions, { true }, canAcquire = { it.code != "antidote" })?.code,
			"the crew cannot serve the antidote's materials: the next servable kind wins",
		)
		assertNull(
			PotionStockPlanner.next(stock, potions, { true }, canAcquire = { false }),
			"with every kind unservable nothing is planned",
		)
	}

	@Test
	fun `canAcquire is only asked of kinds under their trigger`() {
		// The caller's gate may be expensive (catalog reads), so a kind at or
		// above half its target is never asked.
		val healing = potion("health_potion", PotionKind.HEALING)
		val antidote = potion("antidote", PotionKind.OTHER)
		val potions = mapOf(healing.item.code to healing, antidote.item.code to antidote)
		val stock = mapOf("health_potion" to 400, "antidote" to 10)
		val asked = mutableListOf<String>()

		PotionStockPlanner.next(stock, potions, { true }) { need ->
			asked += need.code
			false
		}

		assertEquals(listOf("antidote"), asked, "the gate never pays for a kind at its target")
	}

	@Test
	fun `without a canAcquire gate the old selection stands`() {
		val antidote = potion("antidote", PotionKind.OTHER)
		val boost = potion("health_boost_potion", PotionKind.OTHER)
		val potions = mapOf(antidote.item.code to antidote, boost.item.code to boost)
		val stock = mapOf("antidote" to 10, "health_boost_potion" to 12)

		assertEquals(
			"antidote",
			PotionStockPlanner.next(stock, potions, { true })?.code,
			"the default gate changes nothing: the most depleted kind still wins",
		)
	}
}
