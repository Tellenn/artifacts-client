package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.resource.Resource
import org.springframework.stereotype.Service
import kotlin.math.max

/**
 * Estimates how many **seconds one unit of an item costs to acquire** — the
 * weights behind "cheapest in time" crafting (roadmap #3, crafter). A copper
 * bar is not a chicken wing: the bar is mined (a ~30s gather) then smelted,
 * the wing is a fight. The estimator resolves each item against the
 * upstream catalogs, most-cheaply-first:
 *
 *  1. **a resource drop** — one gather cooldown: `29s + max(1, level/2)`
 *     (the documented gathering cooldown);
 *  2. **a crafted item** — the recursive cost of its recipe's materials plus
 *     one craft (~5s);
 *  3. **a monster drop** — a flat fight estimate;
 *  4. **unknown** — pessimistically expensive, so unplannable materials
 *     never look cheap.
 *
 * The results are memoized per resolution, and recipe cycles are cut off.
 * Estimates, not truth — the ranking only needs to be roughly right.
 */
@Service
class MaterialCostEstimator(
	private val gameApi: GameApi,
) {

	/**
	 * Estimated seconds to acquire one unit of [code].
	 *
	 * [stock] is the shared bank's contents: a unit already banked costs only
	 * [WITHDRAW_SECONDS] (a withdrawal and the walk to the bank), never its
	 * gather/fight/recipe chain - stock already held is cheaper than stock to
	 * acquire. The overlay is a ranking estimate: stock is not decremented
	 * across recipe branches.
	 */
	suspend fun secondsPerUnit(code: String, stock: Map<String, Int> = emptyMap()): Double =
		resolve(code, stock, mutableMapOf(), mutableSetOf())

	/** The resource whose drops include [code] — who can gather it, and where. */
	suspend fun resourceDropping(code: String): Resource? =
		gameApi.docs.resources.getAll(drop = code, page = 1, size = 1).data.firstOrNull()

	/**
	 * Whether some monster drops [code] — an acquirable source the fighter's
	 * combat-chunk lane supplies (no gathering level gates it).
	 */
	suspend fun droppedByMonster(code: String): Boolean =
		gameApi.docs.monsters.getAll(drop = code, page = 1, size = 1).data.isNotEmpty()

	/**
	 * Every monster dropping [code], types included: a NORMAL/ELITE dropper
	 * is a solo roam target, only BOSS/RAID_BOSS droppers make the item group
	 * content the crew must fight together. Complements [droppedByMonster]
	 * (a one-element page cannot tell the two apart).
	 */
	suspend fun monstersDropping(code: String): List<Monster> =
		gameApi.docs.monsters.getAll(drop = code, page = 1, size = MONSTER_PAGE).data

	private suspend fun resolve(
		code: String,
		stock: Map<String, Int>,
		memo: MutableMap<String, Double>,
		resolving: MutableSet<String>,
	): Double {
		memo[code]?.let { return it }
		// Banked stock is already acquired: only the withdrawal is left.
		if ((stock[code] ?: 0) > 0) return WITHDRAW_SECONDS.also { memo[code] = it }
		if (!resolving.add(code)) return UNKNOWN_SECONDS // recipe cycle: cut off pessimistically

		val cost = when {
			else -> {
				val resource = resourceDropping(code)
				when {
					// a gatherer's drop: one gather cooldown per unit
					resource != null -> GATHER_BASE + max(1, resource.level / 2)

					// a crafted item: its recipe's material costs plus one craft
					else -> {
						val craft = gameApi.docs.items.get(code).craft
						when {
							craft != null && craft.items.isNotEmpty() ->
								CRAFT_SECONDS + craft.items.sumOf { it.quantity * resolve(it.code, stock, memo, resolving) }

							droppedByMonster(code) -> MONSTER_FIGHT_SECONDS

							else -> UNKNOWN_SECONDS
						}
					}
				}
			}
		}
		memo[code] = cost
		resolving.remove(code)
		return cost
	}

	companion object {
		/** Gathering cooldown: "29s + max(1, floor(resource level / 2))" — the documented formula. */
		private const val GATHER_BASE = 29.0

		/** "Crafting: about 5s per craft." */
		private const val CRAFT_SECONDS = 5.0

		/** A fight is ~2s/turn for a few turns plus getting there — a rough flat estimate. */
		private const val MONSTER_FIGHT_SECONDS = 12.0

		/** Unknown provenance: expensive enough that the planner avoids depending on it. */
		private const val UNKNOWN_SECONDS = 60.0

		/** A banked unit: the withdrawal and the walk to the bank, nothing to produce. */
		private const val WITHDRAW_SECONDS = 1.0

		/** One page of monster droppers — the whole catalog fits in a page upstream. */
		private const val MONSTER_PAGE = 100
	}
}
