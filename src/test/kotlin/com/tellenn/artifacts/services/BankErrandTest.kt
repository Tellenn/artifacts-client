package com.tellenn.artifacts.services

import com.tellenn.artifacts.support.sampleCharacter
import kotlinx.coroutines.test.runTest
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The errand's contract: the banked state is the safe bank walk
 * ([MovementService.moveToNearestAvailableBank], never the plain
 * nearest-bank walk that fails into a conditional bank) followed by the
 * full deposit. The walk's own 496-skip behavior is pinned in
 * MovementServiceTest; this pins the composition.
 */
class BankErrandTest {

	@Test
	fun `banked walks to the nearest accessible bank and deposits everything`() = runTest {
		val character = sampleCharacter(name = "Kepo")
		val parked = character.copy(mapId = 271)
		val movement = mock(MovementService::class.java)
		val bank = mock(BankService::class.java)
		doReturn(parked).`when`(movement).moveToNearestAvailableBank(character)
		doReturn(parked).`when`(bank).depositAll(parked)

		val after = BankErrand(movement, bank).banked(character)

		assertEquals(parked, after)
		verify(movement).moveToNearestAvailableBank(character)
		verify(bank).depositAll(parked)
	}
}
