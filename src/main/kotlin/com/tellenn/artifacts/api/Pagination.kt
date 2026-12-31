package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.shared.DataPage

/**
 * The client's one pagination policy (audit Phase 3): follow a paginated
 * endpoint to its last page and return every row, in order. The [fetch]
 * lambda owns the endpoint's filters — page and size are the helper's.
 *
 * Every paginated read goes through here; a new endpoint must never
 * re-copy the page-1-then-flatMap skeleton (the drift prompt the audit
 * flagged: twelve copies at the count of this writing, three subtly
 * different).
 */
suspend fun <T> allPages(fetch: suspend (page: Int, size: Int) -> DataPage<T>): List<T> {
	val size = 100
	val first = fetch(1, size)
	val rest = (2..first.pages).flatMap { page -> fetch(page, size).data }
	return first.data + rest
}
