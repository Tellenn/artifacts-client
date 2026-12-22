package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.engine.WorkChunk
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.RoamingCombatService
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves one combat chunk of the shared work pool (roadmap #4): the chunk the
 * character already locked (a chunk spans passes) or the first OPEN chunk only
 * combat can supply (a monster drop). The material is ground with
 * [RoamingCombatService] and the banked progress reported on the chunk from
 * the character's own snapshots ([ChunkDelivery]), never from a shared bank
 * delta.
 *
 * A character that cannot serve a chunk (no winnable monster, a dry bag…)
 * hands it **back to the pool** instead of destroying it, and backs off that
 * item for [RETRY_AFTER]: the crew member who can fight it still serves it,
 * and the failed one stops retrying it every pass without being locked out
 * forever (the gate is a probabilistic verdict).
 *
 * Shared by the roles whose pool specialty is combat ([com.tellenn.artifacts.pilot.CharacterRole.affinity]):
 * the fighter (its first lane, before the task cycle) and the crafter (when
 * nothing is craftable and before it hunts a task).
 */
@Service
class CombatChunkWork(
	private val bus: InterCharacterBus,
	private val costs: MaterialCostEstimator,
	private val roaming: RoamingCombatService,
) {

	/**
	 * Item codes a character already failed to serve, keyed by character name
	 * and mapped to the instant they may be retried: the chunk stays in the
	 * pool for whoever can, but this character backs off instead of retrying
	 * it every pass. A gate refusal is one Monte-Carlo sample, not a proof the
	 * fight is impossible, so the entry expires ([RETRY_AFTER]) instead of
	 * lasting until restart.
	 */
	private val unservable: MutableMap<String, MutableMap<String, Instant>> = ConcurrentHashMap()

	/** The clock behind the retry backoff; overridable in tests. */
	internal var clock: Clock = Clock.systemUTC()

	/**
	 * Whether only monsters supply an item, cached per code: the answer is
	 * stable for the process, and the fighter's yield guard asks it on every
	 * action boundary, so it must not cost a game read each time.
	 */
	private val monsterDrops: MutableMap<String, Boolean> = ConcurrentHashMap()

	/**
	 * Whether [character] has combat work worth serving right now: an OPEN
	 * chunk of a monster-drop item it has not already failed, with no chunk
	 * lock of its own in flight. Cheap by design (in memory after the first
	 * classification): the full winnability gate stays in [serve], which is
	 * where a chunk is actually claimed.
	 */
	suspend fun canServe(character: String): Boolean {
		val chunks = bus.queue()
		if (chunks.any { it.state == ChunkState.LOCKED && it.claimedBy == character }) return false
		return chunks.any { chunk ->
			chunk.state == ChunkState.OPEN &&
				!isUnservable(character, chunk.itemCode) &&
				isMonsterDrop(chunk.itemCode)
		}
	}

	/** How one serve attempt ended. */
	enum class Outcome {
		/** A chunk was worked and its banked progress reported. */
		WORKED,

		/** The grind failed: the chunk was released and no other lane ran. */
		FAILED,

		/** No combat chunk to serve. */
		NONE,
	}

	/** Serve one combat chunk for [character]; the objective says what is chased. */
	suspend fun serve(character: Character, objective: PassObjective = PassObjective.NONE): Outcome {
		val chunk = bus.lockedBy(character.name) ?: claimMonsterDrop(character.name) ?: return Outcome.NONE
		// The chunk's material is a monster drop by construction (only combat
		// supplies what no resource drops): grind it, reporting the loot from
		// the character's own snapshots so the progress stays observable.
		objective.say("Je chasse ${chunk.itemCode} pour ${chunk.requester}")
		val delivery = ChunkDelivery(bus, chunk)
		delivery.observe(character)
		return try {
			val need = chunk.quantity - chunk.banked
			// grind counts the carried loot too: an already-covered need is a
			// bank trip, no wasted travel to the monster.
			if (need > 0) roaming.grind(character, chunk.itemCode, need, delivery::observe)
			else bus.banked(chunk.id, 0)
			Outcome.WORKED
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (failure: Exception) {
			// The need is the crew's, not this character's: release it (banked
			// progress kept) so someone able can serve it, never drop it.
			bus.release(chunk.id)
			// A gate/dry-bag failure is permanent for this character: remember it
			// so the next pass does not claim it again. A transient fight error is
			// retried on the next pass.
			if (failure is IllegalStateException) markUnservable(character.name, chunk.itemCode)
			log.warn(
				"{} released {} ×\"{}\" for {}: {}",
				character.name, chunk.quantity, chunk.itemCode, chunk.requester, failure.message,
			)
			Outcome.FAILED
		}
	}

	/**
	 * Claim the first OPEN chunk only combat can supply: an item no resource
	 * drops (a monster drop) that this character has not already failed.
	 * Gatherable chunks are left to the gatherers.
	 */
	private suspend fun claimMonsterDrop(name: String): WorkChunk? {
		for (chunk in bus.queue()) {
			if (chunk.state != ChunkState.OPEN) continue
			if (!isMonsterDrop(chunk.itemCode)) continue
			if (isUnservable(name, chunk.itemCode)) continue
			return bus.claim(name, chunk.id)
		}
		return null
	}

	/** Whether only monsters supply [itemCode] - cached, see [monsterDrops]. */
	private suspend fun isMonsterDrop(itemCode: String): Boolean {
		monsterDrops[itemCode]?.let { return it }
		val onlyMonsters = costs.resourceDropping(itemCode) == null
		monsterDrops[itemCode] = onlyMonsters
		return onlyMonsters
	}

	/** Whether the item is still in this character's backoff window. */
	private fun isUnservable(name: String, itemCode: String): Boolean {
		val until = unservable[name]?.get(itemCode) ?: return false
		return clock.instant().isBefore(until)
	}

	private fun markUnservable(name: String, itemCode: String) {
		unservable.computeIfAbsent(name) { ConcurrentHashMap() }[itemCode] = clock.instant().plus(RETRY_AFTER)
	}

	companion object {
		/** How long a failed item stays out of one character's rotation before it is retried. */
		internal val RETRY_AFTER: Duration = Duration.ofMinutes(30)

		private val log = LoggerFactory.getLogger(CombatChunkWork::class.java)
	}
}
