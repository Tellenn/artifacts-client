package com.tellenn.artifacts.api.model.stats

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** CharacterStatsSchema — lifetime activity statistics for a character. */
@Serializable
data class CharacterStats(
	@SerialName("monsters_killed") val monstersKilled: Map<String, Int> = emptyMap(),
	@SerialName("resources_gathered") val resourcesGathered: Map<String, Int> = emptyMap(),
	@SerialName("items_crafted") val itemsCrafted: Map<String, Int> = emptyMap(),
	@SerialName("action_counts") val actionCounts: Map<String, Int> = emptyMap(),
	val deaths: Int = 0,
)
