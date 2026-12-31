package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.shared.DataPage
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The one pagination policy: page 1, then every remaining page, in order. */
class PaginationTest {

	private fun page(rows: List<String>, page: Int, pages: Int) = DataPage(
		data = rows,
		total = pages,
		page = page,
		size = 100,
		pages = pages,
	)

	@Test
	fun `every page is fetched in order and flattened`() = runTest {
		val fetched = mutableListOf<Int>()

		val all = allPages { page, size ->
			fetched += page
			assertEquals(100, size, "the helper owns the page size")
			page(listOf("row$page"), page, pages = 3)
		}

		assertEquals(listOf("row1", "row2", "row3"), all)
		assertEquals(listOf(1, 2, 3), fetched)
	}

	@Test
	fun `a single-page endpoint makes exactly one fetch`() = runTest {
		var fetches = 0

		val all = allPages { page, _ ->
			fetches++
			page(listOf("only"), page, pages = 1)
		}

		assertEquals(listOf("only"), all)
		assertEquals(1, fetches, "no page-2 probe on a single-page endpoint")
	}
}
