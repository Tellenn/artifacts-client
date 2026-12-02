package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.shared.DataPage

/**
 * Base for the **documentation APIs**: reference data and reads that are not
 * subject to a character cooldown — items, monsters, maps, bank, logs, …
 * Plain calls, no gating.
 */
abstract class DocumentationApiBase(protected val http: GameApiHttp) {

	protected suspend inline fun <reified T> fetch(path: String, params: Map<String, String?> = emptyMap()): T =
		http.get(path, params)

	/**
	 * Fetches one page of a pagated endpoint. Pass explicit page/size only when
	 * needed; otherwise the server defaults apply.
	 */
	protected suspend inline fun <reified T> fetchPage(
		path: String,
		page: Int? = null,
		size: Int? = null,
		params: Map<String, String?> = emptyMap(),
	): DataPage<T> =
		http.getDirect<DataPage<T>>(
			path,
			params + buildMap {
				page?.let { put("page", it.toString()) }
				size?.let { put("size", it.toString()) }
			},
		)

	/**
	 * Envelope-wrapped POST, not gated: used for the few non-action POSTs
	 * (character create/delete, token generation, combat simulation).
	 */
	protected suspend inline fun <reified T> submit(path: String, body: String? = null): T =
		http.post(path, body)
}
