package com.tellenn.artifacts.engine

import com.tellenn.artifacts.api.CharacterSnapshots
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.support.sampleCharacter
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
		bus.queueWork("Tellenn", "Renoir", "copper", 300)

		val chunks = bus.queue().filter { it.recipient == "Tellenn" }
		assertEquals(listOf(80, 80, 80, 60), chunks.map { it.quantity })
		assertTrue(chunks.all { it.state == ChunkState.OPEN }, "fresh work is open, unclaimed")
	}

	@Test
	fun `chunks are sized to the recipient's bag when a snapshot is known`() {
		val bag = sampleCharacter(name = "Tellenn").copy(inventoryMaxItems = 10)
		val snapshots = object : CharacterSnapshots {
			override fun get(name: String): Character? = bag.takeIf { it.name == name }
			override fun put(character: Character) = Unit
			override fun onAction(responseText: String) = Unit
		}
		val bus = InterCharacterBus(snapshots = snapshots)
		bus.queueWork("Tellenn", "Renoir", "copper", 100)

		val chunks = bus.queue().filter { it.recipient == "Tellenn" }
		assertTrue(chunks.all { it.quantity <= 8 }, "one bag (80% of 10 slots) per chunk: ${chunks.map { it.quantity }}")
		assertEquals(100, chunks.sumOf { it.quantity }, "the whole need is still queued")
	}

	@Test
	fun `claiming locks a chunk to the gatherer — the lock is observable`() {
		val bus = InterCharacterBus()
		bus.queueWork("Tellenn", "Renoir", "copper", 80)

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
	fun `hasWorkFor sees open and own locked chunks without claiming anything`() {
		val bus = InterCharacterBus()
		assertFalse(bus.hasWorkFor("Tellenn"), "no mail, no work")

		bus.queueWork("Tellenn", "Renoir", "copper", 10)
		assertTrue(bus.hasWorkFor("Tellenn"), "an open chunk is work waiting")

		val chunk = bus.claim("Tellenn")!!
		assertTrue(bus.hasWorkFor("Tellenn"), "the character's own lock is work in progress")
		assertEquals(ChunkState.LOCKED, bus.queue().single().state, "the check must not have claimed or changed it")

		bus.banked(chunk.id, 10)
		assertFalse(bus.hasWorkFor("Tellenn"), "a completed chunk leaves no work")
	}

	@Test
	fun `banked units show live progress and complete the chunk`() {
		val bus = InterCharacterBus()
		bus.queueWork("Tellenn", "Renoir", "copper", 80)
		val chunk = bus.claim("Tellenn")!!

		bus.banked(chunk.id, 20)

		assertEquals(20, bus.lockedBy("Tellenn")?.banked, "progress is observable on the lock")
		assertTrue(bus.banked(chunk.id, 60), "20 + 60 = 80: the completing call reports completion")

		assertNull(bus.lockedBy("Tellenn"), "the lock releases with the chunk")
		assertEquals(emptyList(), bus.queue(), "a completed chunk leaves the queue")
	}

	@Test
	fun `reconciling mirrors the current shortfall — open work evaporates, locked work is covered`() {
		val bus = InterCharacterBus()
		bus.queueWork("Tellenn", "Renoir", "copper", 300)
		bus.claim("Tellenn") // one chunk of 80 locked

		// The need shrank to 30: the locked chunk alone covers it.
		bus.queueWork("Tellenn", "Renoir", "copper", 30)
		assertEquals(1, bus.queue().size, "stale open chunks are gone")
		assertEquals(ChunkState.LOCKED, bus.queue().single().state)

		// The need grew to 200: the locked 80 counts as covered, 120 opens up.
		bus.queueWork("Tellenn", "Renoir", "copper", 200)
		val states = bus.queue().sortedBy { it.id }.map { it.state }
		assertEquals(listOf(ChunkState.LOCKED, ChunkState.OPEN, ChunkState.OPEN), states)
		assertEquals(80 + 120, bus.queue().sumOf { it.quantity })
	}

	@Test
	fun `dropping removes a chunk without work`() {
		val bus = InterCharacterBus()
		bus.queueWork("Tellenn", "Renoir", "copper", 40)
		val chunk = bus.claim("Tellenn")!!

		bus.drop(chunk.id)

		assertEquals(emptyList(), bus.queue())
		assertNull(bus.claim("Tellenn"))
	}

	@Test
	fun `expired chunks leave no ghosts`() {
		val clock = TestClock()
		val bus = InterCharacterBus().also { it.clock = clock }
		bus.queueWork("Tellenn", "Renoir", "copper", 40)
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
	fun `releasing a lock returns the chunk to the open queue with its progress`() {
		val bus = InterCharacterBus()
		bus.queueWork("Kepo", "Renoir", "copper", 80)
		val chunk = bus.claim("Kepo")!!
		bus.banked(chunk.id, 20)

		bus.release(chunk.id)

		val open = bus.queue().single()
		assertEquals(ChunkState.OPEN, open.state)
		assertNull(open.claimedBy, "the lock is freed for any gatherer")
		assertEquals(20, open.banked, "banked progress is real work and is kept")
	}

	@Test
	fun `queueing work flags the recipient for the next pass`() {
		val interrupts = InterruptFlag()
		val bus = InterCharacterBus(interrupts)

		bus.queueWork("Kepo", "Renoir", "copper", 40)

		assertNotNull(interrupts.reasonOf("Kepo"), "new material work preempts the gatherer's own activity")
	}

	@Test
	fun `a recipient already on a chunk is not interrupted`() {
		val interrupts = InterruptFlag()
		val bus = InterCharacterBus(interrupts)
		bus.queueWork("Kepo", "Renoir", "copper", 40)
		bus.claim("Kepo")
		interrupts.clear("Kepo")

		bus.queueWork("Kepo", "Renoir", "copper", 40)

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
