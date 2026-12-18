package com.tellenn.artifacts.engine

import com.tellenn.artifacts.api.InterruptFlag
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InterCharacterBusTest {

	/** A controllable clock so expiry can be asserted without waiting. */
	private class TestClock(var now: Instant = Instant.parse("2026-12-07T00:00:00Z")) : Clock() {
		override fun getZone(): ZoneId = ZoneOffset.UTC
		override fun withZone(zone: ZoneId): Clock = this
		override fun instant(): Instant = now
	}

	@Test
	fun `a need splits into chunks of at most 80 units`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 300)

		val chunks = bus.queue()
		assertEquals(listOf(80, 80, 80, 60), chunks.map { it.quantity })
		assertTrue(chunks.all { it.state == ChunkState.OPEN }, "fresh work is open, unclaimed")
	}

	@Test
	fun `the pool is free - any character claims the open chunk, not a designated recipient`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 40)

		val claimed = assertNotNull(bus.claim("Tellenn"))

		assertEquals("Tellenn", claimed.claimedBy, "the requester's role does not own the work")
		assertEquals("Renoir", claimed.requester)
		assertNull(bus.claim("Kepo"), "the chunk is locked: nobody else can take it")
	}

	@Test
	fun `a capability predicate claims only a servable chunk`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "ash_wood", 10)
		bus.queueWork("Renoir", "copper", 10)

		val claimed = assertNotNull(bus.claim("Tellenn") { it.itemCode == "copper" })

		assertEquals("copper", claimed.itemCode)
		assertEquals("ash_wood", bus.queue().single { it.state == ChunkState.OPEN }.itemCode, "the rest stays open")
	}

	@Test
	fun `the goal labels the chunk and reconcile keeps one need per goal`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "egg", 10, goal = "fried_eggs")
		bus.queueWork("Renoir", "egg", 5, goal = "cake")

		assertEquals(
			listOf("cake" to 5, "fried_eggs" to 10),
			bus.queue().map { it.goal to it.quantity }.sortedBy { it.first },
			"two goals needing the same material keep their own open shortfalls",
		)

		bus.queueWork("Renoir", "egg", 3, goal = "fried_eggs")
		assertEquals(
			listOf("cake" to 5, "fried_eggs" to 3),
			bus.queue().map { it.goal to it.quantity }.sortedBy { it.first },
			"a re-queued goal reconciles only its own chunks",
		)
	}

	@Test
	fun `releasing a goal drops its open chunks and keeps the locked ones`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 90, goal = "sword") // 80 + 10
		bus.queueWork("Renoir", "copper", 5, goal = "cake")
		val locked = assertNotNull(bus.claim("Tellenn") { it.goal == "sword" })

		bus.releaseGoal("Renoir", "sword")

		assertEquals(
			listOf(locked.id),
			bus.queue().filter { it.goal == "sword" }.map { it.id },
			"the open sword chunk is gone, the locked one finishes its work",
		)
		assertEquals(ChunkState.LOCKED, bus.queue().single { it.goal == "sword" }.state)
		assertTrue(bus.queue().any { it.goal == "cake" }, "another goal's need is untouched")
		assertTrue(bus.progress().none { it.goal == "sword" }, "the released need's ledger entry is pruned")
	}

	@Test
	fun `claiming a specific chunk never steals another character's lock`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 10)
		val chunk = bus.queue().single()

		assertNotNull(bus.claim("Kepo", chunk.id))
		assertNull(bus.claim("Tellenn", chunk.id), "already locked by Kepo")
	}

	@Test
	fun `claiming locks a chunk to the gatherer - the lock is observable`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 80)

		val claimed = bus.claim("Tellenn")!!

		assertEquals(ChunkState.LOCKED, claimed.state)
		assertEquals("Tellenn", claimed.claimedBy)

		val observable = bus.queue().single()
		assertEquals(ChunkState.LOCKED, observable.state, "the lock shows in the queue")
		assertEquals("Tellenn", observable.claimedBy)
		assertNull(bus.claim("Tellenn"), "nothing else is open to claim")
		assertEquals(claimed.id, bus.lockedBy("Tellenn")?.id, "the lock persists across passes")
	}

	@Test
	fun `hasWork sees open and own locked chunks without claiming anything`() {
		val bus = InterCharacterBus()
		assertFalse(bus.hasWork("Tellenn"), "empty pool, no work")

		bus.queueWork("Renoir", "copper", 10)
		assertTrue(bus.hasWork("Tellenn"), "an open chunk is work waiting")

		val chunk = bus.claim("Tellenn")!!
		assertTrue(bus.hasWork("Tellenn"), "the character's own lock is work in progress")
		assertEquals(ChunkState.LOCKED, bus.queue().single().state, "the check must not have claimed or changed it")

		bus.banked(chunk.id, 10)
		assertFalse(bus.hasWork("Tellenn"), "a completed chunk leaves no work")
	}

	@Test
	fun `banked units show live progress and complete the chunk`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 80)
		val chunk = bus.claim("Tellenn")!!

		bus.banked(chunk.id, 20)

		assertEquals(20, bus.lockedBy("Tellenn")?.banked, "progress is observable on the lock")
		assertTrue(bus.banked(chunk.id, 60), "20 + 60 = 80: the completing call reports completion")

		assertNull(bus.lockedBy("Tellenn"), "the lock releases with the chunk")
		assertEquals(emptyList(), bus.queue(), "a completed chunk leaves the queue")
	}

	@Test
	fun `carried units are display-only - reconcile and completion still count banked`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "iron_ore", 17)
		val chunk = bus.claim("Renoir")!!

		bus.carried(chunk.id, 41)

		val live = bus.lockedBy("Renoir")!!
		assertEquals(41, live.carried, "the claimer's bag is observable live")
		assertEquals(17, live.secured, "the display never exceeds the need")
		assertEquals(0, live.remaining(41), "the need is covered by what is carried")

		bus.queueWork("Renoir", "iron_ore", 17)
		assertEquals(ChunkState.LOCKED, bus.queue().single().state, "reconcile counts banked, not carried: the locked chunk still covers the need")
		assertNotNull(bus.lockedBy("Renoir"), "carried alone never completes a chunk")

		assertTrue(bus.banked(chunk.id, 17), "the banked report completes it")
		assertNull(bus.lockedBy("Renoir"))
	}

	@Test
	fun `releasing a lock clears its carried estimate`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "iron_ore", 17)
		val chunk = bus.claim("Kepo")!!
		bus.carried(chunk.id, 10)

		bus.release(chunk.id)

		assertEquals(0, bus.queue().single().carried, "the next claimer has a different bag")
	}

	@Test
	fun `carried progress on a chunk that is gone or open is a no-op`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "iron_ore", 17)
		val open = bus.queue().single()

		bus.carried(open.id, 5)
		bus.carried(999, 5)

		assertEquals(0, bus.queue().single().carried, "only the lock holder's live bag is recorded")
	}

	@Test
	fun `delivered progress is cumulative - a completed chunk stays counted`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 200, goal = "copper_bar")
		val first = bus.claim("Tellenn")!!

		bus.banked(first.id, 30)
		assertEquals(30, bus.progress().single().delivered, "partial banks count too")
		assertEquals(170, bus.progress().single().remaining, "200 queued - 30 delivered")

		bus.banked(first.id, 50) // completes the chunk: it leaves the queue
		val need = bus.progress().single()
		assertEquals(80, need.delivered, "the completed chunk's units are kept")
		assertEquals(120, need.remaining)
		assertEquals(200, need.total, "the total does not collapse to the remaining shortfall")

		bus.queueWork("Renoir", "copper", 120, goal = "copper_bar") // the requester reconciles
		assertEquals(200, bus.progress().single().total, "reconciling does not reset the advancement")
	}

	@Test
	fun `a new need for the same key starts its progress fresh`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 40, goal = "copper_bar")
		val chunk = bus.claim("Tellenn")!!
		bus.banked(chunk.id, 40) // the need is fully delivered

		bus.queueWork("Renoir", "copper", 40, goal = "copper_bar") // a new craft needs it again

		val need = bus.progress().single()
		assertEquals(0, need.delivered, "the previous need was complete: the new one starts at zero")
		assertEquals(40, need.remaining)
	}

	@Test
	fun `progress expires with its need`() {
		val clock = TestClock()
		val bus = InterCharacterBus().also { it.clock = clock }
		bus.queueWork("Renoir", "copper", 40)
		bus.banked(bus.claim("Tellenn")!!.id, 40)

		clock.now = clock.now.plusSeconds(60 * 31)

		assertEquals(emptyList(), bus.progress(), "a stale need leaves no progress ghost")
	}

	@Test
	fun `reconciling mirrors the current shortfall - open work evaporates, locked work is covered`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 300)
		bus.claim("Tellenn") // one chunk of 80 locked

		// The need shrank to 30: the locked chunk alone covers it.
		bus.queueWork("Renoir", "copper", 30)
		assertEquals(1, bus.queue().size, "stale open chunks are gone")
		assertEquals(ChunkState.LOCKED, bus.queue().single().state)

		// The need grew to 200: the locked 80 counts as covered, 120 opens up.
		bus.queueWork("Renoir", "copper", 200)
		val states = bus.queue().sortedBy { it.id }.map { it.state }
		assertEquals(listOf(ChunkState.LOCKED, ChunkState.OPEN, ChunkState.OPEN), states)
		assertEquals(80 + 120, bus.queue().sumOf { it.quantity })
	}

	@Test
	fun `dropping removes a chunk without work`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 40)
		val chunk = bus.claim("Tellenn")!!

		bus.drop(chunk.id)

		assertEquals(emptyList(), bus.queue())
		assertNull(bus.claim("Tellenn"))
	}

	@Test
	fun `expired chunks leave no ghosts`() {
		val clock = TestClock()
		val bus = InterCharacterBus().also { it.clock = clock }
		bus.queueWork("Renoir", "copper", 40)
		val chunk = bus.claim("Tellenn")

		// A pass's worth of time later the chunk is still live…
		clock.now = clock.now.plusSeconds(60 * 29)
		assertEquals(1, bus.queue().size)
		assertEquals(chunk?.id, bus.lockedBy("Tellenn")?.id)

		// …but the TTL (30 minutes) eventually cleans even a dead loop's lock.
		clock.now = clock.now.plusSeconds(60 * 31)
		assertEquals(emptyList(), bus.queue(), "a moved-on requester leaves nothing observable")
		assertNull(bus.claim("Tellenn"))
		assertNull(bus.lockedBy("Tellenn"))
	}

	@Test
	fun `releasing a lock returns the chunk to the open pool with its progress`() {
		val bus = InterCharacterBus()
		bus.queueWork("Renoir", "copper", 80)
		val chunk = bus.claim("Kepo")!!
		bus.banked(chunk.id, 20)

		bus.release(chunk.id)

		val open = bus.queue().single()
		assertEquals(ChunkState.OPEN, open.state)
		assertNull(open.claimedBy, "the lock is freed for any gatherer")
		assertEquals(20, open.banked, "banked progress is real work and is kept")
	}

	@Test
	fun `queueing work wakes its hint for the next pass`() {
		val interrupts = InterruptFlag()
		val bus = InterCharacterBus(interrupts)

		bus.queueWork("Renoir", "copper", 40, wake = "Kepo")

		assertNotNull(interrupts.reasonOf("Kepo"), "new material work preempts the hinted gatherer's own activity")
		assertNull(interrupts.reasonOf("Tellenn"), "the wake is a hint, not a broadcast")
	}

	@Test
	fun `a character already on a chunk is not interrupted`() {
		val interrupts = InterruptFlag()
		val bus = InterCharacterBus(interrupts)
		bus.queueWork("Renoir", "copper", 40, wake = "Kepo")
		bus.claim("Kepo")
		interrupts.clear("Kepo")

		bus.queueWork("Renoir", "copper", 40, wake = "Kepo")

		assertNull(interrupts.reasonOf("Kepo"), "one chunk at a time: the chunk in flight is never preempted")
	}

	@Test
	fun `the group-up call walks its state machine and clears after the fight`() {
		val bus = InterCharacterBus()
		val call = bus.requestGroupUp(
			bossCode = "boss_x",
			target = GroupUpTarget(mapId = 7, x = 1, y = 2),
			leader = "Cloud",
			participants = listOf("Cloud", "Renoir", "Kepo"),
			requester = "Renoir",
		)
		assertEquals(GroupUpState.REQUESTED, bus.groupUpCall()?.state)

		bus.markGroupUpReady("Renoir")
		bus.markGroupUpReady("Kepo")
		assertEquals(GroupUpState.REQUESTED, bus.groupUpCall()?.state, "the leader is not ready yet")

		bus.markGroupUpReady("Cloud")
		assertEquals(GroupUpState.READY, bus.groupUpCall()?.state, "everyone ready → READY")
		assertEquals(call.id, bus.groupUpCall()?.id)

		assertEquals(GroupUpState.FIGHTING, bus.startGroupUpFight()?.state)
		bus.finishGroupUp()
		assertNull(bus.groupUpCall(), "the call is cleared once the fight happened")
	}

	@Test
	fun `an expired group-up call is cleared`() {
		val clock = TestClock()
		val bus = InterCharacterBus().apply { this.clock = clock }
		bus.requestGroupUp("boss_x", GroupUpTarget(7, 1, 2), "Cloud", listOf("Cloud"), "Renoir")

		clock.now = clock.now.plusSeconds(60 * 31)

		assertNull(bus.groupUpCall(), "a stuck boss never freezes the crew forever")
	}
}
