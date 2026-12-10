package com.tellenn.artifacts.api.documentation

import com.tellenn.artifacts.api.DocumentationApiBase
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.services.wireName

/**
 * The item catalog (`/items`): reference data, not subject to any cooldown.
 *
 * When a [CatalogCache] is wired, reads are served from it (the shared,
 * Mongo-backed snapshot synced at boot) and only unknown codes hit the API.
 */
class ItemsApi(
	http: GameApiHttp,
	private val catalog: CatalogCache? = null,
) : DocumentationApiBase(http) {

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
	): DataPage<Item> {
		val cache = catalog
		// Filters the local snapshot cannot reproduce faithfully still go upstream.
		if (cache == null || name != null || minLevel != null || maxLevel != null) {
			return fetchPage(
				"items", page, size,
				buildMap {
					name?.let { put("name", it) }
					minLevel?.let { put("min_level", it.toString()) }
					maxLevel?.let { put("max_level", it.toString()) }
					type?.let { put("type", it) }
					craftSkill?.let { put("craft_skill", it.wireName) }
					craftMaterial?.let { put("craft_material", it) }
				},
			)
		}
		return cache.items()
			.filter { type == null || it.type == type }
			.filter { craftSkill == null || it.craft?.skill == craftSkill }
			.filter { craftMaterial == null || it.craft?.items?.any { item -> item.code == craftMaterial } == true }
			.toPage(page, size)
	}

	/** One catalog entry by code. */
	suspend fun get(code: String): Item {
		val cache = catalog ?: return fetch<Item>("items/$code")
		cache.items().firstOrNull { it.code == code }?.let { return it }
		return fetch<Item>("items/$code").also { cache.putItem(it) }
	}

	/** Raw upstream catalog, every page — used by the boot sync, bypasses the cache. */
	suspend fun fetchAll(): List<Item> {
		val size = CATALOG_PAGE_SIZE
		val first = fetchPage<Item>("items", page = 1, size = size)
		val all = first.data.toMutableList()
		for (page in 2..first.pages) all += fetchPage<Item>("items", page = page, size = size).data
		return all
	}

	private companion object {
		const val CATALOG_PAGE_SIZE = 100
	}
}
