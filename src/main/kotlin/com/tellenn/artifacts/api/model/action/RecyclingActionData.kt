package com.tellenn.artifacts.api.model.action

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CooledAction
import com.tellenn.artifacts.api.model.shared.Drop
import kotlinx.serialization.Serializable

/** RecyclingItemsSchema — items and gold produced by recycling. */
@Serializable
data class RecyclingItems(
	/** "Objects received." */
	val items: List<Drop>,
	/** "Whether enhanced recycling was used." */
	val enhanced: Boolean = false,
	/** "Gold spent for enhanced recycling." */
	val gold: Int = 0,
)

/** RecyclingSchema — the item to recycle at a workshop. */
@Serializable
data class RecyclingRequest(
	val code: String,
	/** Quantity of items to recycle. */
	val quantity: Int = 1,
	/** Whether to use enhanced recycling (costs gold, better material recovery). */
	val enhanced: Boolean = false,
)

/** RecyclingDataSchema — result of a recycling action. */
@Serializable
data class RecyclingActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Craft details." */
	val details: RecyclingItems,
	/** "Player details." */
	val character: Character,
) : CooledAction
