package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.engine.CharacterJob
import com.tellenn.artifacts.engine.PassObjective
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
 * The task cycle runs under a [CrewHelpGuard] (specs/010-fighter-crew-help): a
 * standing interrupt on the shared seam that unwinds the pass at the next
 * action boundary when combat work Cloud can serve is open, so the crafter
 * never waits for a whole task pass. The guard pauses before the reward trip
 * of a completed task (the task is collected first) and is cleared at pass end.
 *
 * Later: first in line for group-up boss fights and raids (already
 * priority-stepped by the engine, not this job).
 */
@Service
class FighterJob(
	private val gameApi: GameApi,
	private val taskManagement: TaskManagementService,
	private val combatChunks: CombatChunkWork,
	private val interrupts: InterruptFlag,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.FIGHTER

	override val passLabel: String = "Je combats"

	override suspend fun pass(name: String, objective: PassObjective) {
		val character = gameApi.docs.characters.get(name)
		val outcome = combatChunks.serve(character, objective)
		if (outcome == CombatChunkWork.Outcome.WORKED) return
		objective.say("Je fais une tâche")
		// A failed serve backs off for this task pass: re-arming the guard at
		// once would interrupt every action and hammer the game again. The
		// next pass retries the serve at the normal pass cadence.
		val guard = if (outcome == CombatChunkWork.Outcome.FAILED) null else CrewHelpGuard(name, interrupts) {
			combatChunks.canServe(name)
		}
		try {
			guard?.activate()
			taskManagement.work(character) { guard?.pause() }
		} finally {
			guard?.clear()
		}
	}
}

/**
 * The fighter's mid-task help guard (specs/010-fighter-crew-help): a standing
 * interrupt that refuses the next action while combat work the fighter can
 * serve is open.
 *
 * - [State.ACTIVE] during the task cycle: a servable chunk unwinds the pass.
 * - [State.PAUSED] before the reward trip of a completed task: the task is
 *   collected first, never dropped for help.
 * - [State.CLEARED] at pass end (the owning pass clears it in a finally).
 *
 * The standing request is not consumed by the gate; the predicate reads the
 * state, so pausing or clearing lifts the refusal.
 */
class CrewHelpGuard(
	private val character: String,
	private val interrupts: InterruptFlag,
	private val canHelp: suspend () -> Boolean,
) {

	enum class State { ACTIVE, PAUSED, CLEARED }

	@Volatile
	var state: State = State.CLEARED
		private set

	/** Register the standing request; the guard refuses actions while it applies. */
	fun activate() {
		state = State.ACTIVE
		interrupts.requestStanding(character, REASON) { state == State.ACTIVE && canHelp() }
	}

	/** Stop refusing actions without unregistering: used before the reward trip. */
	fun pause() {
		state = State.PAUSED
	}

	/** Unregister the standing request; the pass is over. */
	fun clear() {
		state = State.CLEARED
		interrupts.clearStanding(character, REASON)
	}

	companion object {
		/** The standing interrupt's reason, as logged by the timegate. */
		val REASON = InterruptReason.CREW_HELP
	}
}
