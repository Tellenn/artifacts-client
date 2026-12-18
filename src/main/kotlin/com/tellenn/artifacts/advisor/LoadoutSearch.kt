package com.tellenn.artifacts.advisor

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.simulation.BattleEngine
import com.tellenn.artifacts.simulation.EquippedPotion
import com.tellenn.artifacts.simulation.GearEffects
import org.springframework.stereotype.Service

/** Evaluates one candidate loadout in one fight: the real engine, or a stub in tests. */
fun interface BattleEvaluator {
	suspend fun evaluate(
		candidate: LoadoutCandidate,
		character: Character,
		monster: Monster,
		seed: Long,
	): CandidateOutcome
}

/** A set of proposed items, at most one per slot group and a bounded number of potion stacks. */
data class LoadoutCandidate(val items: List<CraftCandidate> = emptyList()) {

	/** Stable identity across runs: the seed and tie-break input. */
	val key: String = items.map { it.key }.sorted().joinToString("+")

	val setSize: Int get() = items.size

	/**
	 * The RNG seed of this candidate: the base seed folded with [key]. Plain
	 * arithmetic (no platform hash) keeps it identical across JVMs and runs.
	 */
	fun seedFor(base: Long): Long = key.fold(base) { acc, char -> acc * 31 + char.code }

	companion object {
		/** The character as it stands, no proposed item applied. */
		val BASELINE = LoadoutCandidate()
	}
}

/** One simulated candidate: the sample size and what came out of it. */
data class CandidateOutcome(
	val candidate: LoadoutCandidate,
	val battles: Int,
	val wins: Int,
	/** Mean turns across the WON battles (0.0 when nothing was won). */
	val meanTurns: Double,
) {
	/** Win rate in percent (0–100). */
	val winRate: Double get() = if (battles == 0) 0.0 else wins * 100.0 / battles

	val passedGate: Boolean get() = WinGate.passes(this)
}

/** What one search covered: every outcome, and the honest bounds around them. */
data class SearchResult(
	val outcomes: List<CandidateOutcome>,
	val candidates: Int,
	val loadoutsSimulated: Int,
	val truncated: Boolean,
)

/**
 * The bounded loadout search: every single candidate, then pairs only while no
 * single clears the gate, under a hard simulation budget.
 *
 * Pairs cannot outrank a winning single (the ranking prefers the smallest set),
 * so the common query stops after the singles; the budget is what keeps the
 * worst case bounded, and [SearchResult.truncated] is what keeps it honest.
 */
class LoadoutSearch(
	private val evaluator: BattleEvaluator,
	private val maxLoadouts: Int = MAX_LOADOUTS,
) {

	suspend fun search(
		pool: List<CraftCandidate>,
		character: Character,
		monster: Monster,
		maxSetSize: Int,
		seed: Long,
	): SearchResult {
		val outcomes = mutableListOf<CandidateOutcome>()
		var simulated = 0
		var truncated = false

		suspend fun run(candidate: LoadoutCandidate) {
			outcomes += evaluator.evaluate(candidate, character, monster, seed)
			simulated++
		}

		for (candidate in pool) {
			if (simulated >= maxLoadouts) {
				truncated = true
				break
			}
			run(LoadoutCandidate(listOf(candidate)))
		}

		if (!truncated && outcomes.none { it.passedGate }) {
			for (size in 2..maxSetSize) {
				if (truncated || outcomes.any { it.passedGate }) break
				for (combination in combinations(pool, size)) {
					if (simulated >= maxLoadouts) {
						truncated = true
						break
					}
					run(combination)
				}
			}
		}

		return SearchResult(outcomes, pool.size, simulated, truncated)
	}

	/**
	 * Every legal set of [size] candidates, lazily: never two items in the same
	 * slot group, never more potion stacks than utility slots.
	 */
	private fun combinations(pool: List<CraftCandidate>, size: Int): Sequence<LoadoutCandidate> = sequence {
		if (pool.size < size) return@sequence
		val indices = IntArray(size) { it }
		while (true) {
			val items = indices.map(pool::get)
			if (items.distinctBy { it.group }.size == size && items.count { it.isPotion } <= MAX_POTION_STACKS) {
				yield(LoadoutCandidate(items))
			}
			var position = size - 1
			while (position >= 0 && indices[position] == pool.size - size + position) position--
			if (position < 0) break
			indices[position]++
			for (after in position + 1 until size) indices[after] = indices[after - 1] + 1
		}
	}

	companion object {
		/** Hard simulation budget per query: the 5-minute bound's backstop. */
		const val MAX_LOADOUTS = 5000

		/** The game has two utility slots: a set never proposes more potion stacks. */
		const val MAX_POTION_STACKS = 2
	}
}

/**
 * The production evaluator: the local battle engine over the candidate's
 * loadout. It applies equipment with [GearEffects] and consumables through the
 * engine's potion path, then runs the gate's own 30-battle sample with a
 * per-candidate seed.
 */
@Service
class SimulatedBattleEvaluator : BattleEvaluator {

	override suspend fun evaluate(
		candidate: LoadoutCandidate,
		character: Character,
		monster: Monster,
		seed: Long,
	): CandidateOutcome {
		val dressed = GearEffects.withGear(
			base = character,
			removed = candidate.items.mapNotNull { it.replaces },
			added = candidate.items.filterNot { it.isPotion }.map { it.item },
		)
		val potions = candidate.items
			.filter { it.isPotion }
			.map { EquippedPotion.fromItem(it.item, it.quantity) }
		val report = BattleEngine.runSimulation(
			character = dressed,
			monster = monster,
			potions = potions,
			iterations = WinGate.BATTLES,
			seed = candidate.seedFor(seed),
		)
		return CandidateOutcome(candidate, report.battles, report.wins, report.turnsToWinMean)
	}
}
