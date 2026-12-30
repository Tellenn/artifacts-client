package com.tellenn.artifacts.engine

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GroupUpBoardTest {

	/** A controllable clock so expiry can be asserted without waiting. */
	private class TestClock(var now: Instant = Instant.parse("2026-12-07T00:00:00Z")) : Clock() {
		override fun getZone(): ZoneId = ZoneOffset.UTC
		override fun withZone(zone: ZoneId): Clock = this
		override fun instant(): Instant = now
	}

	@Test
	fun `the group-up call walks its state machine and clears after the fight`() {
		val board = GroupUpBoard()
		val call = board.requestGroupUp(
			bossCode = "boss_x",
			target = GroupUpTarget(mapId = 7, x = 1, y = 2),
			leader = "Cloud",
			participants = listOf("Cloud", "Renoir", "Kepo"),
			requester = "Renoir",
		)
		assertEquals(GroupUpState.REQUESTED, board.groupUpCall()?.state)

		board.markGroupUpReady("Renoir")
		board.markGroupUpReady("Kepo")
		assertEquals(GroupUpState.REQUESTED, board.groupUpCall()?.state, "the leader is not ready yet")

		board.markGroupUpReady("Cloud")
		assertEquals(GroupUpState.READY, board.groupUpCall()?.state, "everyone ready → READY")
		assertEquals(call.id, board.groupUpCall()?.id)

		assertEquals(GroupUpState.FIGHTING, board.startGroupUpFight()?.state)
		board.finishGroupUp()
		assertNull(board.groupUpCall(), "the call is cleared once the fight happened")
	}

	@Test
	fun `an expired group-up call is cleared`() {
		val clock = TestClock()
		val board = GroupUpBoard().apply { this.clock = clock }
		board.requestGroupUp("boss_x", GroupUpTarget(7, 1, 2), "Cloud", listOf("Cloud"), "Renoir")

		clock.now = clock.now.plusSeconds(60 * 31)

		assertNull(board.groupUpCall(), "a stuck boss never freezes the crew forever")
	}
}