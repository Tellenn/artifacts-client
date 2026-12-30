package com.tellenn.artifacts.engine

import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.InterruptReason
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

/**
 * One unit of delegated gathering work: produce [quantity] units of
 * [itemCode] for [requester]. A chunk belongs to the **shared pool**, not to a
 * character: whoever can serve it claims it (the lock), so the work is never
 * tied to one crew member. Chunks are [InterCharacterBus.CHUNK_UNITS] units
 * (a bag's worth for most characters), and their whole lifecycle — open,
 * locked with owner, banked and carried progress — is observable through
 * [InterCharacterBus.queue].
 */
data class WorkChunk(
	val id: Long,
	val requester: String,
	val itemCode: String,
	val quantity: Int,
	/** The final item this material serves (the top-level craft), null when unknown. */
	val goal: String? = null,
	val state: ChunkState = ChunkState.OPEN,
	/** The character working this chunk — the lock. */
	val claimedBy: String? = null,
	/** Units the claimer banked so far — live progress. */
	val banked: Int = 0,
	/**
	 * Units of [itemCode] the claimer currently holds, for the report's live
	 * progress. Display only: reconcile and completion never read it.
	 */
	val carried: Int = 0,
	val createdAt: Instant,
) {

	/** Units still to deliver: the need minus what is banked or already in hand. */
	fun remaining(carried: Int): Int = (quantity - banked - carried).coerceAtLeast(0)

	/** What the front shows: delivered or in hand, never past the need. */
	val secured: Int get() = minOf(quantity, banked + carried)
}

/** A chunk's lifecycle: open for claiming, locked by a gatherer. */
enum class ChunkState {
	OPEN,
	LOCKED,
}

/**
 * One material need's cumulative progress: [delivered] units banked through
 * the pool (completed chunks included) against the units still queued for it
 * ([remaining]). Live chunks alone only show what still stands, so [total] is
 * what lets the front show "80/240" instead of only the 160 left.
 */
data class WorkProgress(
	val requester: String,
	val itemCode: String,
	val goal: String?,
	/** Units banked through the pool since the current need started. */
	val delivered: Int,
	/** Units still queued for the need: open and locked chunks, minus their banked progress. */
	val remaining: Int,
	/** When the need last moved: queued, claimed or banked. */
	val updatedAt: Instant,
) {
	/** The need's demand as far as the pool can read it: delivered plus remaining. */
	val total: Int get() = delivered + remaining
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
 * coordination point. v2 replaces one-shot messages with a **shared work
 * pool** — over-gathering stops because the open work always mirrors the
 * requester's *current* shortfall, a claimant locks only what it is about
 * to bank, and every chunk's state is observable.
 *
 * Semantics (see docs/roadmap.md #4):
 * - **Free pool** — a need is queued for the crew, not for a character:
 *   [queueWork] has no recipient. Any character able to serve a chunk claims
 *   it ([claim], with a capability predicate chosen by the caller: a
 *   gatherer's skill level, the fighter for monster drops).
 * - **Chunked** [CHUNK_UNITS] units each; [queueWork] *reconciles*: it
 *   replaces the need's OPEN chunks with the current shortfall (stale open
 *   work evaporates) and never touches LOCKED chunks — in-flight work is
 *   bounded by one chunk.
 * - **Locked on claim** — a character works one chunk at a time, reporting
 *   banked units per pass ([banked]); the chunk completes (and the lock
 *   releases) when the quantity is banked. [lockedBy] continues an
 *   in-flight chunk across passes.
 * - **Expiry** — chunks live [CHUNK_TTL], pruned lazily: a requester that
 *   moved on (or a dead loop) leaves no ghosts.
 * - **A hint may preempt** its own activity: queueing work with a [wake]
 *   candidate flags that character's one-shot interrupt (unless it already
 *   holds a chunk lock), so the current pass unwinds at the next action
 *   boundary. The wake is only a hint: the chunk stays free for anyone.
 * - **Observable** — [queue] is a pure read of every live chunk and
 *   [progress] the cumulative delivery per need (completed chunks included),
 *   for the report API (#6) to expose to the front-end: the queue's
 *   advancement bar is not limited to the remaining total.
 */
@Service
class InterCharacterBus(
	private val interrupts: InterruptFlag = InterruptFlag(),
) {

	private val log = LoggerFactory.getLogger(InterCharacterBus::class.java)

	/** The clock, overridable in tests. */
	internal var clock: Clock = Clock.systemUTC()

	/** Every live chunk of the pool; guarded by [poolLock]. */
	private val chunks = mutableListOf<WorkChunk>()
	private val poolLock = Any()
	private val nextId = AtomicLong()

	/**
	 * Cumulative delivery per material need, completed chunks included;
	 * guarded by [poolLock]. The live chunks only show what still stands, so
	 * this ledger is what keeps a need's whole advancement observable instead
	 * of just its remaining total. Entries expire with the chunks ([CHUNK_TTL]
	 * since their last move) and reset when a fully delivered need is queued
	 * again (a new craft of the same goal starts at zero).
	 */
	private val ledger = mutableMapOf<NeedKey, NeedLedger>()

	/** One material need's identity: the key [queueWork] reconciles on. */
	private data class NeedKey(val requester: String, val itemCode: String, val goal: String?)

	/** A need's ledger entry: units banked and when it last moved. */
	private class NeedLedger(var delivered: Int = 0, var updatedAt: Instant = Instant.EPOCH)

	private val groupUpLock = Any()
	private var groupUp: GroupUpCall? = null
	private val nextGroupUpId = AtomicLong()

	/**
	 * Queue [quantity] units of [itemCode] work for the crew on behalf of
	 * [requester], replacing this need's OPEN chunks with the current
	 * shortfall (LOCKED chunks stay — their remaining quantity counts as
	 * already covered). The whole call never blocks a loop.
	 *
	 * [wake] is a hint, not an owner: that character is flagged for the next
	 * pass (the one-shot interrupt the timegate consumes) unless it already
	 * holds a chunk lock. The queued chunk itself stays free for anyone able
	 * to serve it.
	 *
	 * [goal] is the final item this material serves: it labels the chunk (who
	 * asked, and for what) without changing who may serve it. Reconcile is per
	 * (requester, item, goal), so two goals needing the same material keep
	 * their own open shortfalls instead of overwriting each other.
	 */
	fun queueWork(requester: String, itemCode: String, quantity: Int, wake: String? = null, goal: String? = null) {
		if (quantity <= 0) return
		var inFlight = 0
		val wakeNeeded = synchronized(poolLock) {
			pruneExpired()
			touchNeed(NeedKey(requester, itemCode, goal))
			val locked = chunks.filter {
				it.requester == requester && it.itemCode == itemCode && it.goal == goal && it.state == ChunkState.LOCKED
			}
			inFlight = locked.sumOf { it.quantity - it.banked }
			chunks.removeAll {
				it.requester == requester && it.itemCode == itemCode && it.goal == goal && it.state == ChunkState.OPEN
			}

			var open = quantity - inFlight
			while (open > 0) {
				val chunkSize = minOf(open, CHUNK_UNITS)
				chunks.add(
					WorkChunk(
						id = nextId.incrementAndGet(),
						requester = requester,
						itemCode = itemCode,
						quantity = chunkSize,
						goal = goal,
						createdAt = clock.instant(),
					),
				)
				open -= chunkSize
			}
			wake != null &&
				chunks.none { it.state == ChunkState.LOCKED && it.claimedBy == wake } &&
				chunks.any { it.state == ChunkState.OPEN && it.itemCode == itemCode }
		}
		if (wakeNeeded) wake?.let { interrupts.request(it, WORK_INTERRUPT) }
		log.info(
			"{}: {} units of \"{}\" queued for the crew for \"{}\" ({} already in flight).",
			requester, quantity, itemCode, goal ?: "?", inFlight,
		)
	}

	/**
	 * Whether [claimer] has work to serve: an OPEN chunk in the pool, or a
	 * chunk it already locked. A read only — nothing is claimed.
	 */
	fun hasWork(claimer: String): Boolean = synchronized(poolLock) {
		pruneExpired()
		chunks.any { it.state == ChunkState.OPEN || it.claimedBy == claimer }
	}

	/** The chunk [gatherer] is already working, if any — a lock persists across passes. */
	fun lockedBy(gatherer: String): WorkChunk? = synchronized(poolLock) {
		pruneExpired()
		chunks.firstOrNull { it.state == ChunkState.LOCKED && it.claimedBy == gatherer }
	}

	/**
	 * The first OPEN chunk, locked to [claimer] — or null when none is open.
	 * The claim is the lock: visible in [queue].
	 */
	fun claim(claimer: String): WorkChunk? = claim(claimer) { true }

	/**
	 * The first OPEN chunk [canServe] accepts, locked to [claimer] atomically
	 * (the predicate runs under the pool lock, so nothing can be taken between
	 * the check and the lock). Null when no open chunk is servable.
	 */
	fun claim(claimer: String, canServe: (WorkChunk) -> Boolean): WorkChunk? = synchronized(poolLock) {
		pruneExpired()
		val index = chunks.indexOfFirst { it.state == ChunkState.OPEN && canServe(it) }
		if (index < 0) return@synchronized null
		lock(index, claimer)
	}

	/**
	 * Lock the specific OPEN chunk [chunkId] to [claimer]; null when it is gone
	 * or already taken (another character claimed it first).
	 */
	fun claim(claimer: String, chunkId: Long): WorkChunk? = synchronized(poolLock) {
		pruneExpired()
		val index = chunks.indexOfFirst { it.id == chunkId && it.state == ChunkState.OPEN }
		if (index < 0) return@synchronized null
		lock(index, claimer)
	}

	/** Lock the chunk at [index] to [claimer]. Call under [poolLock]. */
	private fun lock(index: Int, claimer: String): WorkChunk {
		val locked = chunks[index].copy(state = ChunkState.LOCKED, claimedBy = claimer, carried = 0)
		chunks[index] = locked
		return locked
	}

	/**
	 * Record the units of the chunk's item [claimer] currently carries, for
	 * the report's live progress. Display only: [queueWork] reconcile and
	 * completion never read it. A chunk that is gone or no longer locked
	 * (released, completed, expired) is a no-op.
	 */
	fun carried(chunkId: Long, units: Int) = synchronized(poolLock) {
		pruneExpired()
		val index = chunks.indexOfFirst { it.id == chunkId }
		if (index < 0) return@synchronized
		val chunk = chunks[index]
		if (chunk.state != ChunkState.LOCKED) return@synchronized
		val updated = chunk.copy(carried = units.coerceAtLeast(0))
		if (updated != chunk) chunks[index] = updated
	}

	/**
	 * Report [units] banked toward the chunk; completes (removes) it when
	 * the quantity is covered — the lock releases with it. Returns true when
	 * the chunk completed; false when it is still open work (or already
	 * gone — expired or finished elsewhere).
	 */
	fun banked(chunkId: Long, units: Int): Boolean = synchronized(poolLock) {
		pruneExpired()
		val index = chunks.indexOfFirst { it.id == chunkId }
		if (index < 0) return@synchronized false
		val chunk = chunks[index]
		val need = ledger.getOrPut(NeedKey(chunk.requester, chunk.itemCode, chunk.goal)) { NeedLedger() }
		need.delivered += units
		need.updatedAt = clock.instant()
		val updated = chunk.copy(
			banked = chunk.banked + units,
			carried = (chunk.carried - units).coerceAtLeast(0),
		)
		if (updated.banked >= updated.quantity) {
			chunks.removeAt(index)
			log.info("{} completed {}'s chunk: {} ×\"{}\" banked.", updated.claimedBy, updated.requester, updated.quantity, updated.itemCode)
			true
		} else {
			chunks[index] = updated
			false
		}
	}

	/**
	 * Drop a goal's OPEN chunks and its need ledger entries: the requester
	 * cancelled the goal. LOCKED chunks stay untouched — a character is
	 * mid-work and finishes it (its completion recreates the ledger entry it
	 * reports into).
	 */
	fun releaseGoal(requester: String, goal: String) {
		synchronized(poolLock) {
			chunks.removeAll { it.requester == requester && it.goal == goal && it.state == ChunkState.OPEN }
			ledger.keys.removeAll { it.requester == requester && it.goal == goal }
		}
		log.info("{} released the pool need for \"{}\".", requester, goal)
	}

	/** Drop a chunk without working it (unservable, or already covered elsewhere). */
	fun drop(chunkId: Long) = synchronized(poolLock) {
		val index = chunks.indexOfFirst { it.id == chunkId }
		if (index < 0) return@synchronized
		val chunk = chunks.removeAt(index)
		log.info("Dropping the chunk of {} ×\"{}\" for {}.", chunk.quantity, chunk.itemCode, chunk.requester)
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
	 * with its banked progress kept, so anyone can continue it. Used when an
	 * interrupted pass (group-up, event, manual order) abandons its chunk.
	 */
	fun release(chunkId: Long) = synchronized(poolLock) {
		val index = chunks.indexOfFirst { it.id == chunkId }
		if (index < 0) return@synchronized
		val chunk = chunks[index]
		val released = chunk.copy(state = ChunkState.OPEN, claimedBy = null, carried = 0)
		chunks[index] = released
		log.info(
			"{} released {} ×\"{}\" ({} banked) back to the pool.",
			chunk.claimedBy, chunk.quantity, chunk.itemCode, chunk.banked,
		)
	}

	/**
	 * Every live chunk of the pool, expiry-filtered and ordered by item then
	 * id — the observable queue, locks and progress included, for the report
	 * API (#6). A pure read: never consumes or reorders.
	 */
	fun queue(): List<WorkChunk> = synchronized(poolLock) {
		pruneExpired()
		chunks.sortedWith(compareBy({ it.itemCode }, { it.id }))
	}

	/**
	 * Every need's cumulative progress, expiry-filtered and ordered by item
	 * then requester: delivered units against what still stands, completed
	 * chunks included. A pure read like [queue] — the front's advancement bar.
	 */
	fun progress(): List<WorkProgress> = synchronized(poolLock) {
		pruneExpired()
		ledger.mapNotNull { (key, need) ->
			val remaining = chunks
				.filter { it.requester == key.requester && it.itemCode == key.itemCode && it.goal == key.goal }
				.sumOf { it.quantity - it.banked }
			if (need.delivered <= 0 && remaining <= 0) return@mapNotNull null
			WorkProgress(key.requester, key.itemCode, key.goal, need.delivered, remaining, need.updatedAt)
		}.sortedWith(compareBy({ it.itemCode }, { it.requester }))
	}

	/**
	 * Mark [key] as just queued, starting a fresh need when the previous one
	 * was fully delivered (no chunk left for it): its progress restarts at
	 * zero. The caller holds [poolLock].
	 */
	private fun touchNeed(key: NeedKey) {
		val need = ledger.getOrPut(key) { NeedLedger() }
		val stillQueued = chunks.any { it.requester == key.requester && it.itemCode == key.itemCode && it.goal == key.goal }
		if (!stillQueued && need.delivered > 0) need.delivered = 0
		need.updatedAt = clock.instant()
	}

	/** Remove expired chunks and stale ledger entries — the caller holds [poolLock]. */
	private fun pruneExpired() {
		val now = clock.instant()
		chunks.removeAll { !it.createdAt.plus(CHUNK_TTL).isAfter(now) }
		ledger.entries.removeAll { !it.value.updatedAt.plus(CHUNK_TTL).isAfter(now) }
	}

	companion object {
		/** Units one chunk holds: a bag's worth for most characters. */
		const val CHUNK_UNITS: Int = 80

		/** A chunk's lifetime, pruned lazily: a moved-on requester (or dead loop) leaves no ghosts. */
		private val CHUNK_TTL: Duration = Duration.ofMinutes(30)

		/** A group-up call's lifetime: a stuck boss never freezes the crew forever. */
		private val GROUP_UP_TTL: Duration = Duration.ofMinutes(30)

		/** The interrupt reason a queued material request carries. */
		private val WORK_INTERRUPT = InterruptReason.MATERIAL_REQUEST
	}
}
