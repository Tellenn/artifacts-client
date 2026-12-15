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

/**
 * Serves one combat chunk of the shared work pool (roadmap #4): the chunk the
 * character already locked (a chunk spans passes) or the first OPEN chunk only
 * combat can supply (a monster drop). The material is ground with
 * [RoamingCombatService] and the banked progress reported on the chunk.
 *
 * Shared by the roles whose pool specialty is combat ([com.tellenn.artifacts.pilot.CharacterRole.affinity]):
 * the fighter (its first lane, before the task cycle) and the crafter (when
 * nothing is craftable and before it hunts a task).
 */
@Service
class CombatChunkWork(
	private val bus: InterCharacterBus,
	private val bank: BankService,
	private val costs: MaterialCostEstimator,
	private val roaming: RoamingCombatService,
) {

	/** How one serve attempt ended. */
	enum class Outcome {
		/** A chunk was worked and its banked progress reported. */
		WORKED,

		/** The grind failed: the chunk was dropped so it cannot monopolize every pass. */
		FAILED,

		/** No combat chunk to serve. */
		NONE,
	}

	/** Serve one combat chunk for [character]; the objective says what is chased. */
	suspend fun serve(character: Character, objective: PassObjective = PassObjective.NONE): Outcome {
		val chunk = bus.lockedBy(character.name) ?: claimMonsterDrop(character.name) ?: return Outcome.NONE
		// The chunk's material is a monster drop by construction (only combat
		// supplies what no resource drops): grind it, then report what landed in
		// the bank so the chunk's progress stays observable.
		objective.say("Je chasse ${chunk.itemCode} pour ${chunk.requester}")
		val before = bank.contents()[chunk.itemCode] ?: 0
		return try {
			roaming.grind(character, chunk.itemCode, chunk.quantity - chunk.banked)
			val gained = (bank.contents()[chunk.itemCode] ?: 0) - before
			if (gained > 0) bus.banked(chunk.id, gained)
			Outcome.WORKED
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (failure: Exception) {
			// Unservable by this character (no winnable monster, a transient
			// fight error…): drop the chunk and let the caller fall back.
			bus.drop(chunk.id)
			log.warn(
				"{} dropped {} ×\"{}\" for {}: {}",
				character.name, chunk.quantity, chunk.itemCode, chunk.requester, failure.message,
			)
			Outcome.FAILED
		}
	}

	/**
	 * Claim the first OPEN chunk only combat can supply: an item no resource
	 * drops (a monster drop). Gatherable chunks are left to the gatherers.
	 */
	private suspend fun claimMonsterDrop(name: String): WorkChunk? {
		for (chunk in bus.queue()) {
			if (chunk.state != ChunkState.OPEN) continue
			if (costs.resourceDropping(chunk.itemCode) == null) return bus.claim(name, chunk.id)
		}
		return null
	}

	companion object {
		private val log = LoggerFactory.getLogger(CombatChunkWork::class.java)
	}
}
