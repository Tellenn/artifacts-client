package com.tellenn.artifacts.api.model.combat

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Outcome of one combat: fight actions and fight simulations (CombatResultSchema). */
@Serializable
data class CombatResult(
	val result: String,
	val turns: Int,
	val logs: List<String>,
	/** Free-form per-character combat results. */
	@SerialName("character_results") val characterResults: List<JsonObject> = emptyList(),
)
