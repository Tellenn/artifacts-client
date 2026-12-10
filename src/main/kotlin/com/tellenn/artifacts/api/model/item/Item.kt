package com.tellenn.artifacts.api.model.item

import com.tellenn.artifacts.api.model.shared.Condition
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
import kotlinx.serialization.Serializable

/** How and from what an item is crafted (CraftSchema). */
@Serializable
data class Craft(
	val skill: CraftSkill? = null,
	val level: Int? = null,
	val items: List<SimpleItem> = emptyList(),
	val quantity: Int? = null,
)

/** An item of the game (ItemSchema) — the catalog entry, not a owned instance. */
@Serializable
data class Item(
	val name: String,
	val code: String,
	val level: Int,
	val type: String,
	val subtype: String,
	val description: String,
	val conditions: List<Condition> = emptyList(),
	val effects: List<SimpleEffect> = emptyList(),
	val craft: Craft? = null,
	val tradeable: Boolean,
	val recyclable: Boolean = false,
)
