package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.engine.WorkChunk
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.RoamingCombatService
import com.tellenn.artifacts.services.TaskManagementService
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.FIGHTER] (Cloud, skin `vip_founder`).
 *
 * Work order per pass:
 *  1. **help the crew** (roadmap #4/#8) — a monster-drop material chunk queued
 *     by the crafter is served first: grind it with [RoamingCombatService]
 *     (nearest winnable monster, fight, bank) and report the banked progress;
 *  2. **task** — otherwise the task cycle: keep a task, check the local battle
 *     simulator before ever fighting, grind the task's monster, rest under
 *     55% HP, complete and bank ([TaskManagementService]).
 *
 * Later: first in line for group-up boss fights and raids (already
 * priority-stepped by the engine, not this job).
 */
@Service
class FighterJob(
	private val gameApi: GameApi,
	private val taskManagement: TaskManagementService,
	private val roaming: RoamingCombatService,
	private val bus: InterCharacterBus,
	private val bank: BankService,
	private val costs: MaterialCostEstimator,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.FIGHTER

	override val passLabel: String = "Je combats"

	override suspend fun pass(name: String, objective: PassObjective) {
		val character = gameApi.docs.characters.get(name)
		val chunk = bus.lockedBy(name) ?: claimMonsterDrop(name)
		if (chunk == null) {
			objective.say("Je fais une tâche")
			taskManagement.work(character)
			return
		}
		// The chunk's material is a monster drop by construction (the crafter only
		// routes such needs to the fighter): grind it, then report what landed in
		// the bank so the chunk's progress stays observable.
		objective.say("Je chasse ${chunk.itemCode} pour ${chunk.requester}")
		val before = bank.contents()[chunk.itemCode] ?: 0
		try {
			roaming.grind(character, chunk.itemCode, chunk.quantity - chunk.banked)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (failure: Exception) {
			// Unservable by this fighter (no winnable monster, a transient fight
			// error…): drop the chunk so it cannot monopolize every pass, and do
			// the task cycle instead of idling on the retry delay.
			bus.drop(chunk.id)
			log.warn(
				"{} dropped {} ×\"{}\" for {}: {}",
				name, chunk.quantity, chunk.itemCode, chunk.requester, failure.message,
			)
			objective.say("Je fais une tâche")
			taskManagement.work(character)
			return
		}
		val gained = (bank.contents()[chunk.itemCode] ?: 0) - before
		if (gained > 0) bus.banked(chunk.id, gained)
	}

	/**
	 * Claim the first OPEN chunk only a fighter can serve: an item no resource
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
		private val log = LoggerFactory.getLogger(FighterJob::class.java)
	}
}
