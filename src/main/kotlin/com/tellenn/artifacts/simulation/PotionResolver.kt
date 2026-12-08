package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import kotlin.math.min

/**
 * Resolves whether bank potions turn a losing group fight into a winnable one.
 *
 * The fight is simulated without potions first: when it already clears
 * [minRate] on the chosen [metric] nothing is needed and [resolve] returns
 * null. Otherwise it greedily adds one (character, potion) stack at a time,
 * each step keeping the candidate that improves the metric most, up to
 * [UTILITY_SLOTS] stacks per character (the game's two utility slots), until
 * the gate clears ([Resolution]) or no candidate helps any more (null).
 *
 * The metric defaults to the win rate (the boss gate); the raid gate passes
 * `{ it.survivalRate }` instead, because a raid fight is won by surviving the
 * 100-turn cap, not only by killing the boss. A [seed] makes every candidate
 * comparable on the same fights.
 */
object PotionResolver {

	/** Utility slots a character can fill with potion stacks. */
	const val UTILITY_SLOTS = 2

	/** A utility equip's quantity cap, from the game's `EquipSchema` (maximum 100). */
	const val MAX_UTILITY_QUANTITY = 100

	/** A potion plan that clears the gate, with the metric value it reached. */
	data class Resolution(val potions: TeamPotions, val rate: Double)

	suspend fun resolve(
		team: List<Character>,
		monster: Monster,
		bank: Map<String, Int>,
		catalog: Map<String, Item>,
		iterations: Int = 30,
		minRate: Double = 90.0,
		metric: (TeamSimulationReport) -> Double = { it.winRate },
		seed: Long? = null,
	): Resolution? {
		val baseline = metric(BattleEngine.runTeamSimulation(team, monster, iterations, seed))
		if (baseline >= minRate) return null

		val plan = mutableMapOf<String, MutableList<EquippedPotion>>()
		// One bank stack can only be equipped once: budget it across the whole team.
		val stock = bank.toMutableMap()
		var bestRate = baseline
		while (true) {
			var bestCharacter: String? = null
			var bestPotion: EquippedPotion? = null
			var bestCandidateRate = bestRate
			for (character in team) {
				val equipped = plan[character.name].orEmpty()
				if (equipped.size >= UTILITY_SLOTS) continue
				for (code in stock.keys.sorted()) {
					val quantity = min(stock.getValue(code), MAX_UTILITY_QUANTITY)
					if (quantity <= 0) continue
					if (equipped.any { it.code == code }) continue
					val item = catalog[code] ?: continue
					val potion = EquippedPotion.fromItem(item, quantity)
					if (potion.effects.all { it is PotionEffect.Unsupported }) continue

					val trial: TeamPotions = plan.mapValues { it.value.toList() } +
						(character.name to (equipped + potion))
					val rate = metric(BattleEngine.runTeamSimulation(team, monster, iterations, seed, trial))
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
			stock.merge(potion.code, -potion.quantity, Int::plus)
			bestRate = bestCandidateRate
			if (bestRate >= minRate) return Resolution(plan.mapValues { it.value.toList() }, bestRate)
		}
	}
}
