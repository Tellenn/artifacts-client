package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.engine.CharacterJob
import com.tellenn.artifacts.engine.PassObjective
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.MINER] (Tellenn, skin `gold_founder`).
 *
 * Starter: work the nearest copper rocks — fill the bag with copper ore,
 * smelt it all into copper bars at the mining workshop, bank the bars.
 */
@Service
class MinerJob(
	private val work: ResourceProduction,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.MINER

	override val passLabel: String = "Je mine"

	override suspend fun pass(name: String, objective: PassObjective) {
		work.pass(name, SPEC, objective)
	}

	companion object {
		/** Copper rocks → copper bars. Codes pinned from the game encyclopedia. */
		val SPEC = ResourceProduction.Spec(
			resource = "copper_rocks",
			skill = GatheringSkill.MINING,
			product = "copper_bar",
		)
	}
}
