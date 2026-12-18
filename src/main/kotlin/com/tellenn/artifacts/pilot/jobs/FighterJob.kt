package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.services.TaskManagementService
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.FIGHTER] (Cloud, skin `vip_founder`).
 *
 * Work order per pass:
 *  1. **help the crew** (roadmap #4/#8) — a monster-drop material chunk queued
 *     by the crafter is served first, through [CombatChunkWork]: grind it
 *     (nearest winnable monster, fight, bank) and report its progress from
 *     the character's own snapshots;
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
	private val combatChunks: CombatChunkWork,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.FIGHTER

	override val passLabel: String = "Je combats"

	override suspend fun pass(name: String, objective: PassObjective) {
		val character = gameApi.docs.characters.get(name)
		if (combatChunks.serve(character, objective) == CombatChunkWork.Outcome.WORKED) return
		objective.say("Je fais une tâche")
		taskManagement.work(character)
	}
}
