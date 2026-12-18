package com.tellenn.artifacts.advisor

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.simulation.GearLoadout
import org.springframework.stereotype.Service
import kotlin.random.Random

/**
 * The combat craft advisor (roadmap #24): given a monster, find the item or
 * small set of items that wins the solo fight, cheapest first, and say what the
 * crew can craft of each.
 *
 * Read-only by construction: it fetches free game reads (character, monster,
 * item catalog) and the local bank cache, simulates candidates with the local
 * engine, and never crafts, equips, buys, moves or fights.
 */
@Service
class CraftAdvisorService(
	private val gameApi: GameApi,
	private val catalogs: CatalogCache,
	private val bank: BankService,
	private val evaluator: BattleEvaluator,
) {

	private val pool = CandidatePool()
	private val search = LoadoutSearch(evaluator)

	/** Answer [query]: the ranked craftable loadouts, or why the encounter cannot be answered. */
	suspend fun advise(query: AdvisorQuery): AdvisorReportView {
		query.validated()
		val seed = query.seed ?: Random.nextLong()
		val monster = gameApi.docs.monsters.get(query.monsterCode)
		if (monster.type == MonsterType.BOSS || monster.type == MonsterType.RAID_BOSS) {
			return report(
				query = query,
				seed = seed,
				unsupported = "${monster.name} needs a group: the advisor covers solo fights only",
			)
		}

		val character = gameApi.docs.characters.get(query.characterName)
		val items = catalogs.items()
		val catalog = items.associateBy { it.code }
		// The same overlay the simulation just fought with: an overlaid item is
		// worn, so the pool never proposes it again.
		val dressed = GearLoadout.apply(character, query.gearOverlay, catalog)
		val bankStock = runCatching { bank.contents() }.getOrNull()
		val candidates = pool.build(dressed, monster, items, bankStock, query.onlyCraftableNow)

		val baseline = evaluator.evaluate(LoadoutCandidate.BASELINE, dressed, monster, seed)
		val notes = mutableListOf<String>().apply {
			add(FOOD_NOTE)
			add(SAMPLE_NOTE)
			if (bankStock == null) add(BANK_UNKNOWN_NOTE)
			if (candidates.isEmpty()) add(if (query.onlyCraftableNow) NOTHING_CRAFTABLE_NOTE else NOTHING_USABLE_NOTE)
		}

		val result = if (candidates.isEmpty()) {
			SearchResult(emptyList(), candidates = 0, loadoutsSimulated = 0, truncated = false)
		} else {
			search.search(candidates, dressed, monster, query.setSize, seed).also {
				if (it.truncated) notes += TRUNCATED_NOTE
			}
		}
		val ranked = AdvisorRanking.rank(result.outcomes)

		val recommendations = if (baseline.passedGate) {
			// Already winnable: only a craft that kills faster is worth its materials.
			ranked.recommendations.filter { it.meanTurns < baseline.meanTurns }.also {
				if (it.isEmpty()) notes += NO_FASTER_OPTION_NOTE
			}
		} else {
			ranked.recommendations
		}
		val bestAttempt = if (recommendations.isEmpty() && !baseline.passedGate) ranked.bestAttempt else null

		return report(
			query = query,
			seed = seed,
			baselineWinnable = baseline.passedGate,
			recommendations = recommendations.mapIndexed { index, outcome ->
				recommendation(outcome, index + 1, catalog, bankStock)
			},
			bestAttempt = bestAttempt?.let { recommendation(it, 0, catalog, bankStock) },
			bounds = AdvisorBoundsView(
				candidates = result.candidates,
				loadoutsSimulated = result.loadoutsSimulated + 1, // the baseline run
				maxSetSize = query.setSize,
				truncated = result.truncated,
			),
			notes = notes,
		)
	}

	private fun recommendation(
		outcome: CandidateOutcome,
		rank: Int,
		catalog: Map<String, Item>,
		bankStock: Map<String, Int>?,
	) = AdvisorRecommendationView(
		rank = rank,
		setSize = outcome.candidate.setSize,
		items = outcome.candidate.items.map { candidate ->
			AdvisorItemView(
				code = candidate.item.code,
				name = candidate.item.name,
				level = candidate.item.level,
				slot = candidate.slot ?: POTION_SLOT,
				quantity = candidate.quantity,
				craftableNow = candidate.craftableNow,
				missingMaterials = candidate.availability.missing,
				craftSkill = candidate.item.craft?.skill?.name?.lowercase(),
				recipe = recipeOf(candidate, catalog, bankStock),
			)
		},
		battles = outcome.battles,
		wins = outcome.wins,
		winRate = outcome.winRate,
		meanTurns = outcome.meanTurns,
	)

	/**
	 * The proposed item's direct recipe, scaled by the recommended quantity, with
	 * what the bank can pay of each material. An unreadable bank reports zero
	 * banked (never a false "craftable now").
	 */
	private fun recipeOf(
		candidate: CraftCandidate,
		catalog: Map<String, Item>,
		bankStock: Map<String, Int>?,
	): List<AdvisorMaterialView> = candidate.item.craft?.items.orEmpty().map { material ->
		val quantity = material.quantity * candidate.quantity
		val banked = minOf(quantity, bankStock?.get(material.code) ?: 0)
		AdvisorMaterialView(
			code = material.code,
			name = catalog[material.code]?.name ?: material.code,
			quantity = quantity,
			banked = banked,
			missing = quantity - banked,
		)
	}

	private fun report(
		query: AdvisorQuery,
		seed: Long,
		baselineWinnable: Boolean = false,
		recommendations: List<AdvisorRecommendationView> = emptyList(),
		bestAttempt: AdvisorRecommendationView? = null,
		bounds: AdvisorBoundsView = AdvisorBoundsView(
			candidates = 0,
			loadoutsSimulated = 0,
			maxSetSize = query.setSize,
			truncated = false,
		),
		unsupported: String? = null,
		notes: List<String> = emptyList(),
	) = AdvisorReportView(
		query = AdvisorQueryView(
			monster = query.monsterCode,
			character = query.characterName,
			maxSetSize = query.setSize,
			craftableNow = query.onlyCraftableNow,
			gear = query.gearOverlay,
		),
		seed = seed,
		baselineWinnable = baselineWinnable,
		recommendations = recommendations,
		bestAttempt = bestAttempt,
		bounds = bounds,
		unsupported = unsupported,
		notes = notes,
	)

	companion object {
		/** The wire slot of a consumable line. */
		const val POTION_SLOT = "potion"

		const val FOOD_NOTE = "Food is not modelled by the battle simulator and was not ranked."
		const val SAMPLE_NOTE = "The 100% gate over 30 battles is a sample, not proof of a guaranteed win."
		const val BANK_UNKNOWN_NOTE = "The bank could not be read: material availability is unknown."
		const val NOTHING_CRAFTABLE_NOTE = "No candidate item is both craftable by the crew and usable by the character."
		const val NOTHING_USABLE_NOTE = "No candidate item is usable by the character and not already owned."
		const val TRUNCATED_NOTE = "The search hit its bound: this is the best within it, not an exhaustive proof."
		const val NO_FASTER_OPTION_NOTE = "Already winnable: no craft beats the current loadout's turns to win."
	}
}
