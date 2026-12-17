package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.CharacterRoster
import org.springframework.stereotype.Service

/**
 * The hunt fallback shared by every role: one task pass. [TaskManagementService]
 * is the only implementation (the fighter cycle), so a gatherer or the crafter
 * can be sent hunting without depending on the fighter job.
 */
fun interface HuntFallback {
	suspend fun work(character: Character): Character

	/**
	 * One bounded kill of the same task cycle (a single fight, then the
	 * completion if it ended the task), the task kept across passes. The
	 * low-priority hunt: a caller that is only waiting on something else
	 * trains and yields back after one monster instead of leaving for a whole
	 * task pass. Defaults to [work] for implementations without a bounded step.
	 */
	suspend fun train(character: Character): Character = work(character)
}

/**
 * The crew's crafting benchmark (roadmap #3): the crafter's **lowest** crafting
 * level across weapon/gear/jewelry crafting. It is the bottleneck of what the
 * crew can produce, so a character whose own level (the combat equivalent) is
 * 5+ under it is sent hunting to catch up instead.
 */
fun interface CraftingBenchmark {
	suspend fun lowestCraftingLevel(): Int
}

/** Production [CraftingBenchmark]: reads the crafter's live data, lowest skill level wins. */
@Service
class CrafterBenchmark(
	private val gameApi: GameApi,
) : CraftingBenchmark {

	override suspend fun lowestCraftingLevel(): Int {
		val crafter = CharacterRoster.byRole(CharacterRole.CRAFTER) ?: error("the roster has no CRAFTER")
		val character = gameApi.docs.characters.get(crafter.name)
		return minOf(character.weaponcraftingLevel, character.gearcraftingLevel, character.jewelrycraftingLevel)
	}
}
