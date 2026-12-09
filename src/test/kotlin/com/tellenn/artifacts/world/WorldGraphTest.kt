package com.tellenn.artifacts.world

import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.map.MapInteraction
import com.tellenn.artifacts.api.model.map.MapTransition
import com.tellenn.artifacts.api.model.shared.MapLayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class WorldGraphTest {

	private fun tile(
		x: Int,
		y: Int,
		mapId: Int,
		layer: MapLayer = MapLayer.OVERWORLD,
		access: MapAccessType = MapAccessType.STANDARD,
	) = GameMap(
		mapId = mapId,
		name = "Tile",
		skin = "tiles",
		x = x,
		y = y,
		layer = layer,
		access = MapAccess(type = access),
	)

	@Test
	fun `adjacent walkable tiles on one layer form a single grid`() {
		val tiles = listOf(tile(0, 0, 1), tile(1, 0, 2), tile(2, 0, 3), tile(2, 1, 4))
		val grids = computeGrids(tiles)

		assertEquals(1, grids.values.distinct().size, "all connected tiles share one grid")
	}

	@Test
	fun `a blocked tile is never walkable and splits the grid`() {
		val wall = tile(1, 0, 9, access = MapAccessType.BLOCKED)
		val west = tile(0, 0, 1)
		val east = tile(2, 0, 3)
		val grids = computeGrids(listOf(west, wall, east))

		assertEquals(-1, grids[9], "blocked tiles get grid -1")
		assertNotEquals(grids[1], grids[3], "the wall splits west from east")
	}

	@Test
	fun `two islands on the same layer are different grids`() {
		// Interior layer with two separate 1x2 houses.
		val houseA = listOf(tile(0, 0, 1, layer = MapLayer.INTERIOR), tile(0, 1, 2, layer = MapLayer.INTERIOR))
		val houseB = listOf(tile(10, 0, 3, layer = MapLayer.INTERIOR), tile(10, 1, 4, layer = MapLayer.INTERIOR))
		val grids = computeGrids(houseA + houseB)

		assertEquals(grids[1], grids[2], "house A is one grid")
		assertEquals(grids[3], grids[4], "house B is one grid")
		assertNotEquals(grids[1], grids[3], "the two houses are distinct grids")
	}

	@Test
	fun `restricted tiles never join standard grids`() {
		val standard = tile(0, 0, 1)
		val restrictedNeighbour = tile(1, 0, 2, access = MapAccessType.RESTRICTED)
		val restrictedCluster = tile(2, 0, 3, access = MapAccessType.RESTRICTED)
		val grids = computeGrids(listOf(standard, restrictedNeighbour, restrictedCluster))

		assertNotEquals(grids[1], grids[2], "restricted never joins standard")
		assertEquals(grids[2], grids[3], "restricted tiles connect to each other")
	}

	@Test
	fun `the graph exposes transitions and grid lookups`() {
		val landing = tile(5, 5, 20, layer = MapLayer.UNDERGROUND)
		val door = GameMap(
			mapId = 2,
			name = "Door",
			skin = "tiles",
			x = 1,
			y = 0,
			layer = MapLayer.OVERWORLD,
			access = MapAccess(type = MapAccessType.STANDARD),
			interactions = MapInteraction(
				transition = MapTransition(mapId = landing.mapId, x = landing.x, y = landing.y, layer = landing.layer),
			),
		)
		val open = tile(0, 0, 1)
		val graph = WorldGraph(listOf(open, door, landing), mapOf(1 to 0, 2 to 0, 20 to 1))

		assertEquals(listOf(door), graph.transitions)
		assertEquals(0, graph.grid(1))
		assertEquals(1, graph.grid(landing.mapId))
		assertTrue(graph.grid(999) == null, "unknown tiles have no grid")
	}

	@Test
	fun `grid paths chain through the intermediate grids`() {
		// a -> b -> c -> d, one transition per hop; d has no way back.
		val a = tile(0, 0, 1)
		val b = tile(1, 0, 2)
		val c = tile(2, 0, 3)
		val d = tile(3, 0, 4)
		val ab = GameMap(
			mapId = 11, name = "Door AB", skin = "tiles", x = 1, y = 1, layer = MapLayer.OVERWORLD,
			access = MapAccess(type = MapAccessType.STANDARD),
			interactions = MapInteraction(transition = MapTransition(b.mapId, b.x, b.y, b.layer)),
		)
		val bc = GameMap(
			mapId = 12, name = "Hatch BC", skin = "tiles", x = 2, y = 1, layer = MapLayer.OVERWORLD,
			access = MapAccess(type = MapAccessType.STANDARD),
			interactions = MapInteraction(transition = MapTransition(c.mapId, c.x, c.y, c.layer)),
		)
		val cd = GameMap(
			mapId = 13, name = "Portal CD", skin = "tiles", x = 3, y = 1, layer = MapLayer.OVERWORLD,
			access = MapAccess(type = MapAccessType.STANDARD),
			interactions = MapInteraction(transition = MapTransition(d.mapId, d.x, d.y, d.layer)),
		)
		val grids = mapOf(1 to 0, 11 to 0, 2 to 1, 12 to 1, 3 to 2, 13 to 2, 4 to 3)
		val graph = WorldGraph(listOf(a, b, c, d, ab, bc, cd), grids)

		assertEquals(mapOf(0 to setOf(1), 1 to setOf(2), 2 to setOf(3)), graph.gridNeighbours)
		assertEquals(listOf(0, 1, 2, 3), graph.gridPath(0, 3), "a to d goes through b and c")
		assertEquals(listOf(0, 1, 2), graph.gridPath(0, 2), "a to c goes through b")
		assertEquals(listOf(2, 3), graph.gridPath(2, 3))
		assertTrue(graph.gridPath(3, 0) == null, "the chain is one-way — no transitions lead back")
	}

	@Test
	fun `a grid reaches itself as a single-element chain`() {
		val a = tile(0, 0, 1)
		val graph = WorldGraph(listOf(a), mapOf(1 to 7))

		assertEquals(listOf(7), graph.gridPath(7, 7))
	}

	@Test
	fun `walk distance follows the walkable cells, not the straight line`() {
		// A U-shaped room: the wall at (1,0) forces a detour between A and B.
		val a = tile(0, 0, 1)
		val wall = tile(1, 0, 9, access = MapAccessType.BLOCKED)
		val b = tile(2, 0, 2)
		val lowLeft = tile(0, 1, 3)
		val lowMiddle = tile(1, 1, 4)
		val lowRight = tile(2, 1, 5)
		val tiles = listOf(a, wall, b, lowLeft, lowMiddle, lowRight)
		val graph = WorldGraph(tiles, computeGrids(tiles))

		assertEquals(4, graph.walkDistance(1, 2), "A to B goes around the wall: four cells, not Manhattan's two")
		assertEquals(0, graph.walkDistance(1, 1), "a tile reaches itself in no travel")
	}

	@Test
	fun `walk distance refuses other grids and unknown tiles`() {
		val west = tile(0, 0, 1)
		val east = tile(5, 0, 2)
		val graph = WorldGraph(listOf(west, east), mapOf(1 to 0, 2 to 1))

		assertTrue(graph.walkDistance(1, 2) == null, "walking cannot cross grids")
		assertTrue(graph.walkDistance(1, 999) == null, "an unknown tile has no walk distance")
	}
}
