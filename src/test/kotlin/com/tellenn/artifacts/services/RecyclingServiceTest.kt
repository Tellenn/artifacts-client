package com.tellenn.artifacts.services

import kotlin.test.Test
import kotlin.test.assertEquals

class RecyclingServiceTest {

	@Test
	fun `plain recovery is one material per five recipe units, minimum one`() {
		assertEquals(1, RecyclingService.normalRecovery(1))
		assertEquals(1, RecyclingService.normalRecovery(5))
		assertEquals(2, RecyclingService.normalRecovery(6))
		assertEquals(2, RecyclingService.normalRecovery(10))
		assertEquals(3, RecyclingService.normalRecovery(11))
	}

	@Test
	fun `enhanced recovery is 30 percent more, rounded`() {
		assertEquals(1, RecyclingService.enhancedRecovery(3), "1.3 rounds back to 1: paying buys nothing there")
		assertEquals(3, RecyclingService.enhancedRecovery(6), "2.6 rounds up to 3")
		assertEquals(4, RecyclingService.enhancedRecovery(11), "3.9 rounds up to 4")
	}

	@Test
	fun `enhanced gold price grows with the item level brackets`() {
		assertEquals(5, RecyclingService.goldPerIngredient(1))
		assertEquals(5, RecyclingService.goldPerIngredient(20))
		assertEquals(10, RecyclingService.goldPerIngredient(21))
		assertEquals(10, RecyclingService.goldPerIngredient(30))
		assertEquals(15, RecyclingService.goldPerIngredient(31))
		assertEquals(15, RecyclingService.goldPerIngredient(40))
		assertEquals(20, RecyclingService.goldPerIngredient(41))
		assertEquals(20, RecyclingService.goldPerIngredient(45))
		assertEquals(25, RecyclingService.goldPerIngredient(46))
	}
}
