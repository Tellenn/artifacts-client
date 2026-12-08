package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster

/**
 * Resolves whether bank potions turn a losing group fight into a winnable one.
 *
 * The fight is simulated without potions first: when it already clears
 * [minWinRate] nothing is needed and [resolve] returns null. Otherwise it
 * greedily adds one (character, potion) stack at a time, each step keeping the
 * candidate that improves the win rate most, up to [UTILITY_SLOTS] stacks per
 * character (the game's two utility slots), until the gate clears ([Resolution])
 * or no candidate helps any more (null).
 *
 * The defaults mirror the boss gate: 30 battles and a 90% win rate. A [seed]
 * makes every candidate comparable on the same fights.
 */
object PotionResolver {

	/** Utility slots a character can fill with potion stacks. */
	const val UTILITY_SLOTS = 2

	/** A potion plan that clears the gate, with the win rate it reached. */
	data class Resolution(val potions: TeamPotions, val winRate: Double)

	suspend fun resolve(
		team: List<Character>,
		monster: Monster,
		bank: Map<String, Int>,
		catalog: Map<String, Item>,
		iterations: Int = 30,
		minWinRate: Double = 90.0,
		seed: Long? = null,
	): Resolution? {
		val baseline = BattleEngine.runTeamSimulation(team, monster, iterations, seed)
		if (baseline.winRate >= minWinRate) return null

		val plan = mutableMapOf<String, MutableList<EquippedPotion>>()
		var bestRate = baseline.winRate
		while (true) {
			var bestCharacter: String? = null
			var bestPotion: EquippedPotion? = null
			var bestCandidateRate = bestRate
			for (character in team) {
				val equipped = plan[character.name].orEmpty()
				if (equipped.size >= UTILITY_SLOTS) continue
				for (code in bank.keys.sorted()) {
					val quantity = bank.getValue(code)
					if (quantity <= 0) continue
					if (equipped.any { it.code == code }) continue
					val item = catalog[code] ?: continue
					val potion = EquippedPotion.fromItem(item, quantity)
					if (potion.effects.all { it is PotionEffect.Unsupported }) continue

					val trial: TeamPotions = plan.mapValues { it.value.toList() } +
						(character.name to (equipped + potion))
					val rate = BattleEngine.runTeamSimulation(team, monster, iterations, seed, trial).winRate
					if (rate > bestCandidateRate) {
						bestCandidateRate = rate
						bestCharacter = character.name
						bestPotion = potion
					}
				}
			}
			val character = bestCharacter ?: return null
			val potion = bestPotion ?: return null
			plan.getOrPut(character) { mutableListOf() } += potion
			bestRate = bestCandidateRate
			if (bestRate >= minWinRate) return Resolution(plan.mapValues { it.value.toList() }, bestRate)
		}
	}
}
