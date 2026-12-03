package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.pilot.CharacterRole
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.MINER] (Gustave, skin `gold_founder`).
 *
 * Starter: work the nearest copper rocks — fill the bag with copper ore,
 * smelt it all into copper bars at the mining workshop, bank the bars.
 */
@Service
class MinerJob(
	private val work: ResourceProduction,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.MINER

	override suspend fun pass(name: String) = work.pass(name, SPEC)

	companion object {
		/** Copper rocks → copper bars. Codes pinned from the game encyclopedia. */
		val SPEC = ResourceProduction.Spec(resource = "copper_rocks", product = "copper_bar")
	}
}
