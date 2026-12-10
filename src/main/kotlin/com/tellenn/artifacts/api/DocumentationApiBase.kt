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

	/**
	 * Slices an in-memory list with the server's page/size semantics, for
	 * cache-served reads: same [DataPage] shape as an upstream page.
	 */
	protected fun <T> List<T>.toPage(page: Int?, size: Int?): DataPage<T> {
		val currentPage = (page ?: 1).coerceAtLeast(1)
		val pageSize = (size ?: DEFAULT_PAGE_SIZE).coerceAtLeast(1)
		val pages = if (isEmpty()) 0 else (this.size + pageSize - 1) / pageSize
		val from = ((currentPage - 1) * pageSize).coerceAtMost(this.size)
		val to = (from + pageSize).coerceAtMost(this.size)
		return DataPage(
			data = subList(from, to),
			total = this.size,
			page = currentPage,
			size = pageSize,
			pages = pages,
		)
	}

	private companion object {
		/** Upstream's usual default page size. */
		const val DEFAULT_PAGE_SIZE = 50
	}
}
