package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.item.Item
import kotlin.test.Test
import kotlin.test.assertEquals

class FoodStockPlannerTest {

	private fun food(code: String, heal: Int): Food = Food(
		Item(
			name = code,
			code = code,
			level = 1,
			type = "consumable",
			subtype = "food",
			description = "Food.",
			tradeable = true,
		),
		heal,
	)

	private val gudgeon = food("cooked_gudgeon", 75)
	private val wolf = food("cooked_wolf_meat", 200)

	private val foods = mapOf(gudgeon.item.code to gudgeon, wolf.item.code to wolf)

	@Test
	fun `a food at half its target or more is left alone`() {
		val stock = mapOf("cooked_gudgeon" to FoodStockPlanner.TARGET / 2, "cooked_wolf_meat" to FoodStockPlanner.TARGET / 2)

		assertEquals(null, FoodStockPlanner.next(stock, foods, canCook = { true }))
	}

	@Test
	fun `under half triggers, and the highest heal wins`() {
		val stock = mapOf("cooked_gudgeon" to 10, "cooked_wolf_meat" to 10)

		assertEquals("cooked_wolf_meat", FoodStockPlanner.next(stock, foods, canCook = { true })?.code)
	}

	@Test
	fun `banked ingredients beat a higher heal that still needs fishing`() {
		val stock = mapOf("cooked_gudgeon" to 10, "cooked_wolf_meat" to 10)

		val need = FoodStockPlanner.next(
			stock, foods,
			canCook = { true },
			hasMaterials = { it == "cooked_gudgeon" },
		)

		assertEquals("cooked_gudgeon", need?.code, "cook what the bank holds first")
	}

	@Test
	fun `a started refill goes first, even above half`() {
		val stock = mapOf("cooked_gudgeon" to 80, "cooked_wolf_meat" to 10)

		val need = FoodStockPlanner.next(stock, foods, canCook = { true }, restocking = setOf("cooked_gudgeon"))

		assertEquals("cooked_gudgeon", need?.code, "the hysteresis runs a started refill to the target")
	}

	@Test
	fun `a food she cannot cook is skipped`() {
		val stock = mapOf("cooked_gudgeon" to 0, "cooked_wolf_meat" to 0)

		val need = FoodStockPlanner.next(stock, foods, canCook = { it == "cooked_gudgeon" })

		assertEquals("cooked_gudgeon", need?.code)
	}
}
