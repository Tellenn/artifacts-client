package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import org.springframework.stereotype.Service

/**
 * Keeps the alchemist's three trades roughly level (roadmap #21): fishing,
 * cooking and alchemy. Whichever is furthest behind is levelled next, so one
 * skill never runs away from the others:
 *
 *  - **fishing** → the highest fishing spot her fishing level unlocks;
 *  - **cooking / alchemy** → the cheapest-in-time recipe of that skill
 *    ([CraftPlanner.grindChoices]), crafted through the material ladder.
 *
 * Pure planning: it reads the catalogs and returns the activity, never moves
 * or crafts anything.
 */
@Service
class AlchemistLevelPlanner(
	private val gameApi: GameApi,
	private val craftPlanner: CraftPlanner,
) {

	/** The trades balanced against each other. */
	enum class Trade { FISHING, COOKING, ALCHEMY }

	/** What to do next to level: fish a resource, or craft an item of a skill. */
	sealed interface Activity {
		data class Fish(val resource: String) : Activity
		data class Craft(val skill: CraftSkill, val code: String) : Activity
	}

	/**
	 * The next leveling activity: the lowest trade that can be resolved right
	 * now (a trade with nothing available falls through to the next one), or
	 * null when none can.
	 */
	suspend fun next(character: Character): Activity? =
		Trade.entries.sortedBy { character.progress(it) }.firstNotNullOfOrNull { trade ->
			when (trade) {
				Trade.FISHING -> bestFishingSpot(character)?.let { Activity.Fish(it) }
				Trade.COOKING -> bestCraft(character, CraftSkill.COOKING)
				Trade.ALCHEMY -> bestCraft(character, CraftSkill.ALCHEMY)
			}
		}

	/**
	 * The opportunistic cook: the simplest cooking recipe the bank can fully
	 * pay for, with no ingredient another trade uses, or null when there is
	 * nothing banked to cook. Unlike [next] it ignores the trade balance and
	 * the food stock target: usable banked ingredients are cooked right away.
	 */
	suspend fun quickCook(character: Character, stock: Map<String, Int>): Activity.Craft? =
		craftPlanner.bankCookChoices(character, stock).firstOrNull()
			?.let { Activity.Craft(CraftSkill.COOKING, it.code) }

	/** Level plus the fraction of the way to the next one: balance inside a level too. */
	private fun Character.progress(trade: Trade): Double {
		val (level, xp, maxXp) = when (trade) {
			Trade.FISHING -> Triple(fishingLevel, fishingXp, fishingMaxXp)
			Trade.COOKING -> Triple(cookingLevel, cookingXp, cookingMaxXp)
			Trade.ALCHEMY -> Triple(alchemyLevel, alchemyXp, alchemyMaxXp)
		}
		return level + if (maxXp > 0) xp.toDouble() / maxXp else 0.0
	}

	private suspend fun bestCraft(character: Character, skill: CraftSkill): Activity.Craft? =
		craftPlanner.grindChoices(character, listOf(skill)).firstOrNull()?.let { Activity.Craft(skill, it.code) }

	/**
	 * The highest fishing spot her fishing level unlocks, or null when she
	 * cannot fish any yet. The world graph decides reachability at execution
	 * time, like any gatherer's tile.
	 */
	private suspend fun bestFishingSpot(character: Character): String? {
		val size = 100
		val first = gameApi.docs.resources.getAll(skill = GatheringSkill.FISHING, page = 1, size = size)
		val all = first.data + (2..first.pages).flatMap { page ->
			gameApi.docs.resources.getAll(skill = GatheringSkill.FISHING, page = page, size = size).data
		}
		return all.filter { it.level <= character.fishingLevel }.maxByOrNull { it.level }?.code
	}
}
