package com.tellenn.artifacts.command

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The manual orders' per-order field rules, no API involved. */
class ManualCommandTest {

	@Test
	fun `gather needs a code, the quantity optional but positive`() {
		assertEquals(ManualCommand(code = "copper_ore"), ManualCommand(code = "copper_ore").validated(ManualOrder.GATHER))
		assertEquals(
			ManualCommand(code = "copper_ore", quantity = 80),
			ManualCommand(code = "copper_ore", quantity = 80).validated(ManualOrder.GATHER),
		)
		assertFailsWith<IllegalArgumentException> { ManualCommand().validated(ManualOrder.GATHER) }
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(code = "copper_ore", quantity = 0).validated(ManualOrder.GATHER)
		}
	}

	@Test
	fun `fight needs a monster`() {
		assertEquals(ManualCommand(monster = "chicken"), ManualCommand(monster = "chicken").validated(ManualOrder.FIGHT))
		assertFailsWith<IllegalArgumentException> { ManualCommand().validated(ManualOrder.FIGHT) }
	}

	@Test
	fun `grind needs a monster, a drop and a positive quantity`() {
		val complete = ManualCommand(monster = "chicken", code = "chicken_wing", quantity = 5)
		assertEquals(complete, complete.validated(ManualOrder.GRIND))
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(code = "chicken_wing", quantity = 5).validated(ManualOrder.GRIND)
		}
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(monster = "chicken", quantity = 5).validated(ManualOrder.GRIND)
		}
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(monster = "chicken", code = "chicken_wing", quantity = -1).validated(ManualOrder.GRIND)
		}
	}

	@Test
	fun `merchant sell needs a merchant, an item and a positive quantity`() {
		val complete = ManualCommand(npc = "merchant", code = "merchant_dust", quantity = 3)
		assertEquals(complete, complete.validated(ManualOrder.MERCHANT_SELL))
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(code = "merchant_dust", quantity = 3).validated(ManualOrder.MERCHANT_SELL)
		}
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(npc = "merchant", code = "merchant_dust").validated(ManualOrder.MERCHANT_SELL)
		}
	}

	@Test
	fun `group-up needs a boss monster`() {
		assertEquals(
			ManualCommand(monster = "boss_x"),
			ManualCommand(monster = "boss_x").validated(ManualOrder.GROUP_UP),
		)
		assertFailsWith<IllegalArgumentException> { ManualCommand().validated(ManualOrder.GROUP_UP) }
	}

	@Test
	fun `the character override rides along every order and must not be blank`() {
		val gather = ManualCommand(code = "copper_ore", character = "Kepo")
		assertEquals(gather, gather.validated(ManualOrder.GATHER))
		val fight = ManualCommand(monster = "chicken", character = "Cloud")
		assertEquals(fight, fight.validated(ManualOrder.FIGHT))
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(code = "copper_ore", character = " ").validated(ManualOrder.GATHER)
		}
	}

	@Test
	fun `bank item orders need a code and a positive quantity`() {
		val complete = ManualCommand(code = "iron_ore", quantity = 2)
		assertEquals(complete, complete.validated(ManualOrder.BANK_DESTROY))
		assertEquals(complete, complete.validated(ManualOrder.BANK_USE))
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(quantity = 2).validated(ManualOrder.BANK_DESTROY)
		}
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(code = "iron_ore").validated(ManualOrder.BANK_USE)
		}
		assertFailsWith<IllegalArgumentException> {
			ManualCommand(code = "iron_ore", quantity = 0).validated(ManualOrder.BANK_DESTROY)
		}
	}

	@Test
	fun `the objective detail summarizes only the fields the order uses`() {
		assertEquals("copper_ore ×100", ManualCommand(code = "copper_ore", quantity = 100).objectiveDetail())
		assertEquals("chicken", ManualCommand(monster = "chicken").objectiveDetail())
		assertEquals(
			"buy #42 ×5",
			ManualCommand(action = GeAction.BUY, orderId = "42", quantity = 5).objectiveDetail(),
		)
		assertEquals(
			"create_sell copper_dagger ×2 @15",
			ManualCommand(action = GeAction.CREATE_SELL, code = "copper_dagger", quantity = 2, price = 15).objectiveDetail(),
		)
		assertEquals("", ManualCommand().objectiveDetail())
	}
}
