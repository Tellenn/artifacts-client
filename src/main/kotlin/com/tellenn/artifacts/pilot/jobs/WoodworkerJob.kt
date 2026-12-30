package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.engine.CharacterJob
import com.tellenn.artifacts.engine.PassObjective
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.WOODWORKER] (Kepo, skin `robin_hood`).
 *
 * Starter: work the nearest ash tree — fill the bag with ash wood, saw it
 * all into ash planks at the woodcutting workshop, bank the planks. Past the
 * plank's teaching window the shared pass trades it for the best XP-giving
 * woodcutting recipe it can gather (spruce at level 12): the loop levels
 * instead of repeating a dead craft. Later: feed craft materials to the
 * crafters when they call for them.
 */
@Service
class WoodworkerJob(
	private val work: ResourceProduction,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.WOODWORKER

	override val passLabel: String = "Je bûcheronne"

	override suspend fun pass(name: String, objective: PassObjective) {
		work.pass(name, SPEC, objective)
	}

	companion object {
		/** Ash trees → ash planks. Codes pinned from the game encyclopedia. */
		val SPEC = ResourceProduction.Spec(
			resource = "ash_tree",
			skill = GatheringSkill.WOODCUTTING,
			product = "ash_plank",
		)
	}
}
