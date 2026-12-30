package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.GroupUpBoard
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.engine.WorkChunk
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.InventoryFill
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
 * **Group content is not solo work** (roadmap #4's boss half): a chunk whose
 * item only boss-type monsters drop can never be ground — the roaming lane
 * targets NORMAL/ELITE monsters only — so it is never claimed here. Instead
 * [requestGroupFights] asks the group-up lane ([GroupUpService]) for the boss
 * that drops it: the crew's trio fights together, each participant loots and
 * banks independently, and the requester's next reconcile completes the need
 * from the bank. The chunk itself stays open, unclaimed, until then.
 *
 * Shared by the roles whose pool specialty is combat ([com.tellenn.artifacts.crew.CharacterRole.affinity]):
 * the fighter (its first lane, before the task cycle) and the crafter (when
 * nothing is craftable and before it hunts a task).
 */
@Service
class CombatChunkWork(
	private val pool: WorkPool,
	private val groupUps: GroupUpBoard,
	private val costs: MaterialCostEstimator,
	private val roaming: RoamingCombatService,
	private val groupUp: GroupUpService,
	private val gameApi: GameApi,
	private val bank: BankService,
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

	/** The clock behind the retry backoffs; overridable in tests. */
	internal var clock: Clock = Clock.systemUTC()

	/**
	 * Whether only monsters supply an item, cached per code: the answer is
	 * stable for the process, and the fighter's yield guard asks it on every
	 * action boundary, so it must not cost a game read each time.
	 */
	private val monsterDrops: MutableMap<String, Boolean> = ConcurrentHashMap()

	/**
	 * Item codes whose every dropper is group content (a boss or a raid
	 * boss), cached per code like [monsterDrops]: no NORMAL/ELITE monster
	 * drops them, so the solo roaming lane can never supply the item — the
	 * crew's group-up fights the boss instead ([requestGroupFights]).
	 */
	private val groupContentDrops: MutableMap<String, Boolean> = ConcurrentHashMap()

	/**
	 * Item codes whose group-up ask was refused (no boss passes the team
	 * gate), mapped to the instant they may be asked for again: like a failed
	 * grind, a refusal is one sample, not a proof — the crew gears up — so it
	 * expires ([RETRY_AFTER]) instead of lasting until restart.
	 */
	private val groupUpRefused: MutableMap<String, Instant> = ConcurrentHashMap()

	/**
	 * Whether [character] has combat work worth serving right now: an OPEN
	 * chunk of a monster-drop item it has not already failed, with no chunk
	 * lock of its own in flight. Group-content chunks (boss-only drops) do
	 * not count — they are the trio's work, not a solo grind, and must not
	 * hold the fighter's task pass hostage. Cheap by design (in memory after
	 * the first classification): the full winnability gate stays in [serve],
	 * which is where a chunk is actually claimed.
	 */
	suspend fun canServe(character: String): Boolean {
		val chunks = pool.queue()
		if (chunks.any { it.state == ChunkState.LOCKED && it.claimedBy == character }) return false
		return chunks.any { chunk ->
			chunk.state == ChunkState.OPEN &&
				!isUnservable(character, chunk.itemCode) &&
				isMonsterDrop(chunk.itemCode) &&
				!isGroupContentDrop(chunk.itemCode)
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
		requestGroupFights(character, objective)
		val chunk = pool.lockedBy(character.name) ?: claimMonsterDrop(character.name) ?: return Outcome.NONE
		// The chunk's material is a monster drop by construction (only combat
		// supplies what no resource drops): grind it, reporting the loot from
		// the character's own snapshots so the progress stays observable.
		objective.say("Je chasse ${chunk.itemCode} pour ${chunk.requester}")
		val delivery = ChunkDelivery(pool, chunk)
		delivery.observe(character)
		return try {
			val need = chunk.quantity - chunk.banked
			// grind counts the carried loot too: an already-covered need is a
			// bank trip, no wasted travel to the monster.
			if (need > 0) roaming.grind(character, chunk.itemCode, need, delivery::observe)
			else pool.banked(chunk.id, 0)
			Outcome.WORKED
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (failure: Exception) {
			// The need is the crew's, not this character's: release it (banked
			// progress kept) so someone able can serve it, never drop it.
			pool.release(chunk.id)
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
	 * Gatherable chunks are left to the gatherers, and boss-only drops are
	 * left to the group-up lane — a solo grind of them can only fail.
	 */
	private suspend fun claimMonsterDrop(name: String): WorkChunk? {
		for (chunk in pool.queue()) {
			if (chunk.state != ChunkState.OPEN) continue
			if (!isMonsterDrop(chunk.itemCode)) continue
			if (isGroupContentDrop(chunk.itemCode)) continue
			if (isUnservable(name, chunk.itemCode)) continue
			return pool.claim(name, chunk.id)
		}
		return null
	}

	/**
	 * Ask the group-up lane for the boss behind the pool's group-content
	 * chunks — the one combat work this lane cannot serve solo. One ask per
	 * pass, the first qualifying chunk only: a call is one fight for one
	 * item, and the next pass re-evaluates against the fresh loot anyway.
	 *
	 * The coverage gate counts the **whole crew**: a group fight loots every
	 * participant independently (boss rewards are granted per character), so
	 * the units the characters still carry — the previous fight's loot in
	 * transit — already count toward the need, bank stock included. No second
	 * call is posted while that covers the chunk; the loot banks on the
	 * participants' next passes and the requester's reconcile closes the need
	 * from the bank.
	 *
	 * A live call suppresses the ask entirely (one fight at a time); a
	 * refused one (no winnable boss) backs the item off like a failed grind,
	 * so a too-strong boss is retried at the [RETRY_AFTER] cadence, not every
	 * pass.
	 */
	private suspend fun requestGroupFights(character: Character, objective: PassObjective) {
		if (groupUps.groupUpCall() != null) return
		val chunk = pool.queue().firstOrNull {
			it.state == ChunkState.OPEN &&
				!isGroupUpRefused(it.itemCode) &&
				isMonsterDrop(it.itemCode) &&
				isGroupContentDrop(it.itemCode)
		} ?: return
		val remaining = chunk.quantity - chunk.banked
		val covered = (bank.contents()[chunk.itemCode] ?: 0) +
			gameApi.docs.account.myCharacters().sumOf { InventoryFill.carried(it, chunk.itemCode) }
		if (covered >= remaining) return
		if (groupUp.requestBossFor(chunk.itemCode, character)) {
			objective.say("Je convoque la troupe pour ${chunk.itemCode}")
			return
		}
		groupUpRefused[chunk.itemCode] = clock.instant().plus(RETRY_AFTER)
		log.warn(
			"{}: no group-up could be posted for {} ×\"{}\" ({} needs it) — retrying in {}.",
			character.name, remaining, chunk.itemCode, chunk.requester, RETRY_AFTER,
		)
	}

	/** Whether only monsters supply [itemCode] - cached, see [monsterDrops]. */
	private suspend fun isMonsterDrop(itemCode: String): Boolean {
		monsterDrops[itemCode]?.let { return it }
		val onlyMonsters = costs.resourceDropping(itemCode) == null
		monsterDrops[itemCode] = onlyMonsters
		return onlyMonsters
	}

	/** Whether only group monsters (boss/raid boss) drop [itemCode] - cached, see [groupContentDrops]. */
	private suspend fun isGroupContentDrop(itemCode: String): Boolean {
		groupContentDrops[itemCode]?.let { return it }
		val droppers = costs.monstersDropping(itemCode)
		val groupOnly = droppers.isNotEmpty() &&
			droppers.all { it.type == MonsterType.BOSS || it.type == MonsterType.RAID_BOSS }
		groupContentDrops[itemCode] = groupOnly
		return groupOnly
	}

	/** Whether the item is still in this character's backoff window. */
	private fun isUnservable(name: String, itemCode: String): Boolean {
		val until = unservable[name]?.get(itemCode) ?: return false
		return clock.instant().isBefore(until)
	}

	/** Whether the item's group-up ask is still in its backoff window. */
	private fun isGroupUpRefused(itemCode: String): Boolean {
		val until = groupUpRefused[itemCode] ?: return false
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
