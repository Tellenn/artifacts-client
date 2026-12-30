package com.tellenn.artifacts.engine

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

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
 * The group-up board (roadmap #4): the single live boss rendezvous of the
 * crew — the material-work half of the old bus lives in [WorkPool]. The
 * board is a **passive store**: it holds the call and walks it through its
 * states, but the group-up lane ([com.tellenn.artifacts.pilot.GroupUpService])
 * owns everything around it — flagging the participants (the one-shot
 * interrupts), the boss gate, the gear, and the fight call itself.
 *
 * One live call at a time: a new request replaces the previous. A call
 * expires after [GROUP_UP_TTL] — checked lazily on read, so a stuck boss
 * never freezes the crew forever.
 */
@Service
class GroupUpBoard {

	private val log = LoggerFactory.getLogger(GroupUpBoard::class.java)

	/** The clock, overridable in tests. */
	internal var clock: Clock = Clock.systemUTC()

	private val groupUpLock = Any()
	private var groupUp: GroupUpCall? = null
	private val nextGroupUpId = AtomicLong()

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

	private companion object {
		/** A group-up call's lifetime: a stuck boss never freezes the crew forever. */
		private val GROUP_UP_TTL: Duration = Duration.ofMinutes(30)
	}
}