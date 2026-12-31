package com.tellenn.artifacts.simulation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The engagement gate's doctrine, pinned: only certain wins are fought
 * (100% over 30 battles, the owner's call of 2026-12-31). A drift of either
 * number here fails the suite before any lane quietly re-diverges.
 */
class SimGateTest {

	@Test
	fun `a certain win clears the gate`() {
		assertTrue(SimGate.passes(100.0))
	}

	@Test
	fun `anything short of a certain win is refused`() {
		assertFalse(SimGate.passes(99.9), "one loss in a hundred is not a certain win")
		assertFalse(SimGate.passes(90.0), "the old 90% threshold is refused")
		assertFalse(SimGate.passes(0.0))
	}

	@Test
	fun `the doctrine is one gate of every win over thirty battles`() {
		assertEquals(100.0, SimGate.MIN_WIN_RATE)
		assertEquals(30, SimGate.BATTLES)
	}
}
