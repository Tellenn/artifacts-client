package com.tellenn.artifacts.engine

import com.tellenn.artifacts.api.CharacterSnapshots
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.services.InventoryFill
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * One unit of delegated gathering work: produce [quantity] units of
 * [itemCode] for [requester], banked by [recipient]. Chunks are one bag each
 * (≤ the recipient's unload threshold, [InterCharacterBus.CHUNK_UNITS] before
 * its first snapshot) so the work is split finely and a gatherer can bank one
 * chunk per pass, and their whole lifecycle — open, locked with owner and
 * banked progress — is observable through [InterCharacterBus.queue].
 */
data class WorkChunk(
	val id: Long,
	val recipient: String,
	val requester: String,
	val itemCode: String,
	val quantity: Int,
	val state: ChunkState = ChunkState.OPEN,
	/** The gatherer working this chunk — the lock. */
	val claimedBy: String? = null,
	/** Units the claimer banked so far — live progress. */
	val banked: Int = 0,
	val createdAt: Instant,
)

/** A chunk's lifecycle: open for claiming, locked by a gatherer. */
enum class ChunkState {
	OPEN,
	LOCKED,
}

/** The boss tile a group-up meets on. */
data class GroupUpTarget(val mapId: Int, val x: Int, val y: Int)

/** A group-up request's lifecycle. */
enum class GroupUpState {
	/** Posted: participants are travelling and equipping. */
	REQUESTED,
	/** Every participant reported ready — the leader may start the fight. */
	READY,
	/** The leader started the fight. */
	FIGHTING,
	/** Abandoned (expired or unserviceable) — and cleared. */
	FAILED,
}

/**
 * One crew rendezvous for a boss fight (roadmap #4 group-up): who leads, the
 * boss, the tile everyone meets on, and who is coming. Local-only object,
 * no upstream counterpart (the fight itself is `POST .../action/fight` with
 * `participants`).
 */
data class GroupUpCall(
	val id: Long,
	val bossCode: String,
	val target: GroupUpTarget,
	/** Who initiates the fight (v1: the fighter). */
	val leader: String,
	val participants: List<String>,
	val requestedBy: String,
	val state: GroupUpState = GroupUpState.REQUESTED,
	/** Participants that finished travelling and equipping. */
	val ready: Set<String> = emptySet(),
	val createdAt: Instant,
)

/**
 * The inter-character bus (roadmap #4): the only cross-character
 * coordination point. v2 replaces one-shot messages with a **chunked work
 * queue** — over-gathering stops because the open work always mirrors the
 * requester's *current* shortfall, a claimant locks only what it is about
 * to bank, and every chunk's state is observable.
 *
 * Semantics (see docs/roadmap.md #4):
 * - **Chunked** — a need of N units becomes chunks of at most one bag each
 *   ([chunkUnitsFor]: the recipient's unload threshold from its snapshot,
 *   [CHUNK_UNITS] before any snapshot is known); [queueWork] *reconciles*: it
 *   replaces the need's OPEN chunks with the current shortfall (stale open
 *   work evaporates) and never touches LOCKED chunks — in-flight work is
 *   bounded by one chunk.
 * - **Locked on claim** — a gatherer works one chunk at a time, reporting
 *   banked units per pass ([banked]); the chunk completes (and the lock
 *   releases) when the quantity is banked. [lockedBy] continues an
 *   in-flight chunk across passes.
 * - **Expiry** — chunks live [CHUNK_TTL], pruned lazily: a requester that
 *   moved on (or a dead loop) leaves no ghosts.
 * - **Request preempts** the recipient's own activity: queueing work flags
 *   its one-shot interrupt (unless it already holds a chunk lock), so the
 *   current pass unwinds at the next action boundary and the next pass
 *   serves the queue first.
 * - **Observable** — [queue] is a pure read of every live chunk, for the
 *   report API (#6) to expose to the front-end.
 */
@Service
class InterCharacterBus(
	private val interrupts: InterruptFlag = InterruptFlag(),
	/**
	 * The crew's last known character snapshots: chunk sizes follow the
	 * recipient's bag. Optional so tests and standalone harnesses stay
	 * snapshot-free (the legacy fixed size then applies).
	 */
	private val snapshots: CharacterSnapshots? = null,
) {

	private val log = LoggerFactory.getLogger(InterCharacterBus::class.java)

	/** The clock, overridable in tests. */
	internal var clock: Clock = Clock.systemUTC()

	private val chunksById = ConcurrentHashMap<Long, WorkChunk>()
	private val mailboxes = ConcurrentHashMap<String, MutableList<WorkChunk>>()
	private val nextId = AtomicLong()

	private val groupUpLock = Any()
	private var groupUp: GroupUpCall? = null
	private val nextGroupUpId = AtomicLong()

	/**
	 * Queue [quantity] units of [itemCode] work for [recipient] on behalf of
	 * [requester], replacing this need's OPEN chunks with the current
	 * shortfall (LOCKED chunks stay — their remaining quantity counts as
	 * already covered). The whole call never blocks a loop.
	 *
	 * The recipient is flagged for the next pass (the one-shot interrupt the
	 * timegate consumes) unless it already holds a chunk lock: new material
	 * work outranks its own activity, but never preempts a chunk in flight.
	 */
	fun queueWork(recipient: String, requester: String, itemCode: String, quantity: Int) {
		if (quantity <= 0) return
		val mailbox = mailboxes.getOrPut(recipient) { mutableListOf() }
		var inFlight = 0
		val working = synchronized(mailbox) {
			pruneExpired(mailbox)
			val locked = mailbox.filter { it.requester == requester && it.itemCode == itemCode && it.state == ChunkState.LOCKED }
			inFlight = locked.sumOf { it.quantity - it.banked }
			mailbox.removeAll { it.requester == requester && it.itemCode == itemCode && it.state == ChunkState.OPEN }

			var open = quantity - inFlight
			val chunkUnits = chunkUnitsFor(recipient)
			while (open > 0) {
				val chunkSize = minOf(open, chunkUnits)
				val chunk = WorkChunk(
					id = nextId.incrementAndGet(),
					recipient = recipient,
					requester = requester,
					itemCode = itemCode,
					quantity = chunkSize,
					createdAt = clock.instant(),
				)
				chunksById[chunk.id] = chunk
				mailbox.add(chunk)
				open -= chunkSize
			}
			mailbox.any { it.state == ChunkState.LOCKED && it.claimedBy == recipient }
		}
		if (!working) interrupts.request(recipient, WORK_INTERRUPT)
		log.info("{} -> {}: {} units of \"{}\" queued ({} already in flight).", requester, recipient, quantity, itemCode, inFlight)
	}

	/**
	 * Whether [recipient] has work to serve: an OPEN chunk waiting for it, or a
	 * chunk it already locked. A read only — nothing is claimed.
	 */
	fun hasWorkFor(recipient: String): Boolean {
		val mailbox = mailboxes[recipient] ?: return false
		return synchronized(mailbox) {
			pruneExpired(mailbox)
			mailbox.any { it.state == ChunkState.OPEN || it.claimedBy == recipient }
		}
	}

	/** The chunk [gatherer] is already working, if any — a lock persists across passes. */
	fun lockedBy(gatherer: String): WorkChunk? {
		val mailbox = mailboxes[gatherer] ?: return null
		return synchronized(mailbox) {
			pruneExpired(mailbox)
			mailbox.firstOrNull { it.state == ChunkState.LOCKED && it.claimedBy == gatherer }
		}
	}

	/**
	 * The first OPEN chunk for [recipient], locked to its claimer — or null
	 * when none is open. The claim is the lock: visible in [queue].
	 */
	fun claim(recipient: String): WorkChunk? {
		val mailbox = mailboxes.getOrPut(recipient) { mutableListOf() }
		return synchronized(mailbox) {
			pruneExpired(mailbox)
			val index = mailbox.indexOfFirst { it.state == ChunkState.OPEN }
			if (index < 0) return@synchronized null
			val locked = mailbox[index].copy(state = ChunkState.LOCKED, claimedBy = recipient)
			mailbox[index] = locked
			chunksById[locked.id] = locked
			locked
		}
	}

	/**
	 * Report [units] banked toward the chunk; completes (removes) it when
	 * the quantity is covered — the lock releases with it. Returns true when
	 * the chunk completed; false when it is still open work (or already
	 * gone — expired or finished elsewhere).
	 */
	fun banked(chunkId: Long, units: Int): Boolean {
		val chunk = chunksById[chunkId] ?: return false
		val mailbox = mailboxes[chunk.recipient] ?: return false
		return synchronized(mailbox) {
			pruneExpired(mailbox)
			val index = mailbox.indexOfFirst { it.id == chunkId }
			if (index < 0) return@synchronized false
			val updated = mailbox[index].copy(banked = mailbox[index].banked + units)
			if (updated.banked >= updated.quantity) {
				mailbox.removeAt(index)
				chunksById.remove(chunkId)
				log.info("{} completed {}'s chunk: {} ×\"{}\" banked.", chunk.claimedBy, chunk.requester, chunk.quantity, chunk.itemCode)
				true
			} else {
				mailbox[index] = updated
				chunksById[chunkId] = updated
				false
			}
		}
	}

	/** Drop a chunk without working it (unservable, or already covered elsewhere). */
	fun drop(chunkId: Long) {
		val chunk = chunksById.remove(chunkId) ?: return
		mailboxes[chunk.recipient]?.let { mailbox ->
			synchronized(mailbox) { mailbox.removeAll { it.id == chunkId } }
		}
		log.info("Dropping the chunk of {} ×\"{}\" for {}.", chunk.quantity, chunk.itemCode, chunk.recipient)
	}

	/**
	 * Post a group-up request (roadmap #4): [leader] will start the boss fight,
	 * [participants] travel to [target] and equip for it. One live call at a
	 * time; a new request replaces the previous. The caller is responsible for
	 * flagging the participants (the interrupt) and for the boss gate.
	 */
	fun requestGroupUp(
		bossCode: String,
		target: GroupUpTarget,
		leader: String,
		participants: List<String>,
		requester: String,
	): GroupUpCall = synchronized(groupUpLock) {
		val call = GroupUpCall(
			id = nextGroupUpId.incrementAndGet(),
			bossCode = bossCode,
			target = target,
			leader = leader,
			participants = participants,
			requestedBy = requester,
			createdAt = clock.instant(),
		)
		groupUp = call
		log.info(
			"{} asks for a group-up on \"{}\": {} led by {}, meeting at map {} ({},{}).",
			requester, bossCode, participants, leader, target.mapId, target.x, target.y,
		)
		call
	}

	/** The live call, if any; an expired one is failed and cleared. */
	fun groupUpCall(): GroupUpCall? = synchronized(groupUpLock) {
		val call = groupUp ?: return null
		if (!call.createdAt.plus(GROUP_UP_TTL).isAfter(clock.instant())) {
			groupUp = null
			log.warn("Group-up call {} expired before anyone fought.", call.id)
			return null
		}
		call
	}

	/** Record [name] as travelled + equipped; the call turns READY once everyone is. */
	fun markGroupUpReady(name: String): GroupUpCall? = updateGroupUp { call ->
		if (call.state != GroupUpState.REQUESTED || name !in call.participants) return@updateGroupUp call
		val ready = call.ready + name
		call.copy(ready = ready, state = if (ready.containsAll(call.participants)) GroupUpState.READY else call.state)
	}

	/** The leader starts the fight (READY → FIGHTING). */
	fun startGroupUpFight(): GroupUpCall? = updateGroupUp { call ->
		if (call.state == GroupUpState.READY) call.copy(state = GroupUpState.FIGHTING) else call
	}

	/** The fight happened: clear the call so everyone resumes their job. */
	fun finishGroupUp(): GroupUpCall? = synchronized(groupUpLock) {
		val call = groupUp ?: return null
		groupUp = null
		log.info("Group-up {} on \"{}\" is over.", call.id, call.bossCode)
		call
	}

	/** Abandon the live call (unserviceable). */
	fun failGroupUp(): GroupUpCall? = synchronized(groupUpLock) {
		val call = groupUp ?: return null
		groupUp = null
		log.warn("Group-up {} on \"{}\" failed.", call.id, call.bossCode)
		call.copy(state = GroupUpState.FAILED)
	}

	private fun updateGroupUp(change: (GroupUpCall) -> GroupUpCall): GroupUpCall? = synchronized(groupUpLock) {
		val call = groupUp ?: return null
		val updated = change(call)
		if (updated != call) groupUp = updated
		updated
	}

	/**
	 * Release a lock without completing the work: the chunk returns to OPEN
	 * with its banked progress kept, so any gatherer can continue it. Used
	 * when an interrupted pass (group-up) abandons its chunk.
	 */
	fun release(chunkId: Long) {
		val chunk = chunksById[chunkId] ?: return
		val mailbox = mailboxes[chunk.recipient] ?: return
		synchronized(mailbox) {
			val index = mailbox.indexOfFirst { it.id == chunkId }
			if (index < 0) return
			val released = mailbox[index].copy(state = ChunkState.OPEN, claimedBy = null)
			mailbox[index] = released
			chunksById[chunkId] = released
			log.info(
				"{} released {} ×\"{}\" ({} banked) back to the queue.",
				chunk.claimedBy, chunk.quantity, chunk.itemCode, chunk.banked,
			)
		}
	}

	/**
	 * Every live chunk across every mailbox, expiry-filtered — the
	 * observable queue, locks and progress included, for the report API
	 * (#6) to expose later. A pure read: never consumes or reorders.
	 */
	fun queue(): List<WorkChunk> {
		val now = clock.instant()
		return mailboxes.values.asSequence()
			.flatMap { it.toList() }
			.filter { it.createdAt.plus(CHUNK_TTL).isAfter(now) }
			.sortedWith(compareBy({ it.recipient }, { it.itemCode }, { it.id }))
			.toList()
	}

	/** Remove expired chunks from a mailbox — the caller holds its monitor. */
	private fun pruneExpired(mailbox: MutableList<WorkChunk>) {
		val now = clock.instant()
		val expired = mailbox.filter { !it.createdAt.plus(CHUNK_TTL).isAfter(now) }
		if (expired.isNotEmpty()) {
			mailbox.removeAll(expired)
			expired.forEach { chunksById.remove(it.id) }
		}
	}

	/**
	 * Units one chunk of [recipient]'s work may hold: its unload threshold
	 * (one gather pass, [InventoryFill.target]), or [CHUNK_UNITS] when no
	 * snapshot of it is known yet (or the snapshot has no usable bag size).
	 */
	private fun chunkUnitsFor(recipient: String): Int =
		snapshots?.get(recipient)?.let { InventoryFill.target(it) }?.takeIf { it > 0 } ?: CHUNK_UNITS

	companion object {
		/** Fallback chunk size before the recipient's bag is known: 80 units. */
		const val CHUNK_UNITS: Int = 80

		/** A chunk's lifetime, pruned lazily: a moved-on requester (or dead loop) leaves no ghosts. */
		private val CHUNK_TTL: Duration = Duration.ofMinutes(30)

		/** A group-up call's lifetime: a stuck boss never freezes the crew forever. */
		private val GROUP_UP_TTL: Duration = Duration.ofMinutes(30)

		/** The interrupt reason a queued material request carries. */
		private const val WORK_INTERRUPT = "material request"
	}
}
