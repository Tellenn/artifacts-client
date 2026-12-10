package com.tellenn.artifacts.world

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.MapLayer
import kotlinx.coroutines.test.runTest
import org.mockito.Mockito.argThat
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MongoWorldGraphTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val gameApi = mock(GameApi::class.java)

	private fun tile(id: Int, x: Int, y: Int) = GameMap(
		mapId = id,
		name = "Map $id",
		skin = "grass",
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun record(map: GameMap, grid: Int) = WorldTileRecord(
		mapId = map.mapId,
		payload = json.encodeToString(GameMap.serializer(), map),
		grid = grid,
	)

	@Test
	fun `upsertAll merges the changed map, re-renders grids and persists every tile`() = runTest {
		val tiles = mock(WorldTileRepository::class.java)
		`when`(tiles.findAll()).thenReturn(listOf(record(tile(1, 0, 0), 0), record(tile(2, 1, 0), 0)))
		val graph = MongoWorldGraph(gameApi, tiles)

		val updated = graph.upsertAll(listOf(tile(3, 10, 10)))

		assertEquals(setOf(1, 2, 3), updated.tilesById.keys)
		assertTrue(updated.gridByMapId.values.all { it >= 0 })
		verify(tiles).saveAll(
			argThat<Iterable<WorldTileRecord>> { records ->
				records.map { it.mapId }.toSet() == setOf(1, 2, 3) &&
					records.all { it.grid == updated.gridByMapId[it.mapId] }
			},
		)

		// The cache is swapped: the next read needs no store round-trip.
		assertEquals(setOf(1, 2, 3), graph.world().tilesById.keys)
		verify(tiles, times(1)).findAll()
	}
}
