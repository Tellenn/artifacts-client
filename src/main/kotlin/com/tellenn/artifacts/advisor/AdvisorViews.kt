package com.tellenn.artifacts.advisor

/** The normalized query, echoed back so a report is reproducible from its own body. */
data class AdvisorQueryView(
	val monster: String,
	val character: String,
	val maxSetSize: Int,
	val craftableNow: Boolean,
	/** The equipment overlay the baseline was dressed with (empty when none). */
	val gear: Map<String, String> = emptyMap(),
)

/** One recipe material of a proposed item, with what the bank can pay of it. */
data class AdvisorMaterialView(
	val code: String,
	val name: String,
	/** Units needed for the recommended quantity (recipe units × stack). */
	val quantity: Int,
	/** Units the bank holds, capped at [quantity]. */
	val banked: Int,
	/** [quantity] − [banked] (the whole quantity when the bank is unknown). */
	val missing: Int,
)

/** One proposed item: an equipment piece in its slot, or a potion stack. */
data class AdvisorItemView(
	val code: String,
	val name: String,
	/** The item's catalog level: the ranking's cheapest-first ladder. */
	val level: Int,
	/** The equipment slot, or `potion` for a consumable stack. */
	val slot: String,
	val quantity: Int,
	val craftableNow: Boolean,
	/** Direct recipe materials the bank cannot cover (empty when craftable now). */
	val missingMaterials: Map<String, Int>,
	/** The catalog craft skill, lowercase (`weaponcrafting`, `alchemy`, …); null without a recipe. */
	val craftSkill: String? = null,
	/** Every direct recipe material with its required, banked and missing quantities. */
	val recipe: List<AdvisorMaterialView> = emptyList(),
)

/** One ranked loadout with its simulated outcome. */
data class AdvisorRecommendationView(
	val rank: Int,
	val setSize: Int,
	val items: List<AdvisorItemView>,
	val battles: Int,
	val wins: Int,
	val winRate: Double,
	/** Mean turns across the WON battles. */
	val meanTurns: Double,
)

/** What the search actually covered: a bounded best, never an exhaustive proof. */
data class AdvisorBoundsView(
	val candidates: Int,
	val loadoutsSimulated: Int,
	val maxSetSize: Int,
	val truncated: Boolean,
)

/** The advisor's answer: ranked winners, the closest attempt, and the search's bounds. */
data class AdvisorReportView(
	val query: AdvisorQueryView,
	val seed: Long,
	/** Whether the character's current loadout already clears the gate. */
	val baselineWinnable: Boolean,
	val recommendations: List<AdvisorRecommendationView>,
	/** The best non-winning option when nothing clears the gate, else null. */
	val bestAttempt: AdvisorRecommendationView? = null,
	val bounds: AdvisorBoundsView,
	/** A reason the encounter cannot be evaluated (group-only boss, …), else null. */
	val unsupported: String? = null,
	val notes: List<String> = emptyList(),
)
