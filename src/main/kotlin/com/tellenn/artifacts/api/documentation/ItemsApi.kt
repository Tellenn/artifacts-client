package com.tellenn.artifacts.api.documentation

import com.tellenn.artifacts.api.DocumentationApiBase
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.item.Item

/**
 * The item catalog (`/items`): reference data, not subject to any cooldown.
 */
class ItemsApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse the whole catalog, optionally filtered. */
	suspend fun getAll(
		name: String? = null,
		minLevel: Int? = null,
		maxLevel: Int? = null,
		type: String? = null,
		craftSkill: CraftSkill? = null,
		craftMaterial: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<Item> = fetchPage(
		"items", page, size,
		buildMap {
			name?.let { put("name", it) }
			minLevel?.let { put("min_level", it.toString()) }
			maxLevel?.let { put("max_level", it.toString()) }
			type?.let { put("type", it) }
			craftSkill?.let { put("craft_skill", it.serialName) }
			craftMaterial?.let { put("craft_material", it) }
		},
	)

	/** One catalog entry by code. */
	suspend fun get(code: String): Item = fetch("items/$code")

	private val CraftSkill.serialName: String
		get() = when (this) {
			CraftSkill.WEAPONCRAFTING -> "weaponcrafting"
			CraftSkill.GEARCRAFTING -> "gearcrafting"
			CraftSkill.JEWELRYCRAFTING -> "jewelrycrafting"
			CraftSkill.COOKING -> "cooking"
			CraftSkill.WOODCUTTING -> "woodcutting"
			CraftSkill.MINING -> "mining"
			CraftSkill.ALCHEMY -> "alchemy"
		}
}
