package com.tellenn.artifacts.world

import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.MapLayer

/**
 * The local world graph: every tile by map id, the pre-rendered walkable grid
 * each tile belongs to, and the tiles hosting transitions. Immutable
 * in-memory snapshot of the persisted store, used for route planning.
 *
 * From the transitions it also derives the **grid connectivity**: the
 * adjacency map (`a → b, b → c, c → d`) and, rendered once at construction,
 * the shortest grid chain between every pair of grids — so "to go from grid a
 * to grid d, pass through b and c" is a lookup, not a search.
 */
class WorldGraph(
	tiles: List<GameMap>,
	/** Walkable grid (connected component) per tile map id; -1 = blocked. */
	val gridByMapId: Map<Int, Int>,
) {
	val tilesById: Map<Int, GameMap> = tiles.associateBy { it.mapId }

	/** Tiles indexed by layer and position, for walking distances. */
	private val tilesByLayerAndPosition: Map<MapLayer, Map<Pair<Int, Int>, GameMap>> =
		tilesById.values.groupBy { it.layer }.mapValues { (_, layerTiles) -> layerTiles.associateBy { it.x to it.y } }

	/** Tiles hosting a transition — the links between grids. */
	val transitions: List<GameMap> = tiles.filter { it.interactions.transition != null }

	/**
	 * Grid adjacency from the transitions: from each grid, the grids its
	 * transitions land in. Constructed strictly — a transition on a blocked or
	 * unknown tile means the graph is out of sync and fails loudly.
	 */
	val gridNeighbours: Map<Int, Set<Int>> = run {
		val neighbours = mutableMapOf<Int, MutableSet<Int>>()
		for (entrance in transitions) {
			val hop = checkNotNull(entrance.interactions.transition)
			val from = grid(entrance.mapId)
			checkNotNull(from) { "Transition on map ${entrance.mapId} sits on an unknown tile — the world graph is out of sync; refresh it." }
			val to = grid(hop.mapId)
			checkNotNull(to) { "Transition on map ${entrance.mapId} lands on unknown tile ${hop.mapId} — the world graph is out of sync; refresh it." }
			check(from >= 0 && to >= 0) {
				"Transition on map ${entrance.mapId} touches a blocked tile (grid $from -> $to) — the world graph is out of sync; refresh it."
			}
			if (from == to) continue
			neighbours.getOrPut(from) { mutableSetOf() }.add(to)
		}
		neighbours
	}

	/** All-pairs shortest grid chains, rendered once at construction. */
	private val gridPaths: Map<Int, Map<Int, List<Int>>> =
		gridByMapId.values.filter { it >= 0 }.distinct().associateWith { shortestPaths(it) }

	/** The walkable grid of a tile, null when the tile is not in the graph. */
	fun grid(mapId: Int): Int? = gridByMapId[mapId]

	/**
	 * Shortest walk between two tiles of the same walkable grid, in travelled
	 * maps (cells): a BFS over 4-neighbours, the same walk the game's A* sees.
	 * Null when either tile is unknown or blocked, they sit in different grids
	 * (walking cannot cross grids — a transition is needed), or no path
	 * connects them.
	 */
	fun walkDistance(fromMapId: Int, toMapId: Int): Int? {
		if (fromMapId == toMapId) return 0
		val from = tilesById[fromMapId] ?: return null
		val grid = grid(fromMapId)?.takeIf { it >= 0 } ?: return null
		if (grid(toMapId) != grid) return null
		val seen = mutableSetOf(fromMapId)
		val queue = ArrayDeque<Pair<GameMap, Int>>()
		queue += from to 0
		while (queue.isNotEmpty()) {
			val (current, distance) = queue.removeFirst()
			for ((dx, dy) in WALK_STEPS) {
				val neighbour = tilesByLayerAndPosition[current.layer]?.get(current.x + dx to current.y + dy) ?: continue
				if (neighbour.mapId in seen || grid(neighbour.mapId) != grid) continue
				if (neighbour.mapId == toMapId) return distance + 1
				seen += neighbour.mapId
				queue += neighbour to distance + 1
			}
		}
		return null
	}

	/**
	 * The chain of grids from [fromGrid] to [toGrid], both included — e.g.
	 * `[a, b, c, d]` means: a reaches d through b and c. Single element when
	 * both grids are the same; null when unreachable.
	 */
	fun gridPath(fromGrid: Int, toGrid: Int): List<Int>? = gridPaths[fromGrid]?.get(toGrid)

	/** BFS over [gridNeighbours] from one grid: the shortest chain to every reachable grid. */
	private fun shortestPaths(fromGrid: Int): Map<Int, List<Int>> {
		val parent = mutableMapOf(fromGrid to fromGrid)
		val queue = ArrayDeque<Int>()
		queue += fromGrid
		while (queue.isNotEmpty()) {
			val grid = queue.removeFirst()
			for (neighbour in gridNeighbours[grid].orEmpty()) {
				if (neighbour in parent) continue
				parent[neighbour] = grid
				queue += neighbour
			}
		}
		return parent.keys.associateWith { to ->
			buildList {
				add(to)
				var current = to
				while (current != fromGrid) {
					current = parent.getValue(current)
					add(current)
				}
			}.asReversed()
		}
	}
}

/**
 * Pre-render the walkable grids of the world: connected components of
 * non-blocked tiles, where two tiles are adjacent when they sit side by side
 * on the same layer. Restricted tiles never join standard/conditional ones
 * ("restricted maps cannot communicate with normal maps"), so they form their
 * own grids. Blocked tiles are never walkable and get grid -1.
 *
 * With grids known, a route can be planned exactly: a walk is only valid
 * within one grid, transitions are the only cross-grid edges — the game's A*
 * sees the same obstacles we do, so a planned walk cannot fail with 595
 * "No path available".
 */
fun computeGrids(tiles: List<GameMap>): Map<Int, Int> {
	val grids = mutableMapOf<Int, Int>()
	tiles.filter { it.access.type == MapAccessType.BLOCKED }.forEach { grids[it.mapId] = -1 }

	val walkable = tiles.filter { it.access.type != MapAccessType.BLOCKED }
	val byLayerAndPosition = walkable.groupBy { it.layer }
		.mapValues { (_, layerTiles) -> layerTiles.associateBy { it.x to it.y } }

	var nextGrid = 0
	for (tile in walkable) {
		if (tile.mapId in grids) continue
		val queue = ArrayDeque<GameMap>()
		queue += tile
		grids[tile.mapId] = nextGrid
		while (queue.isNotEmpty()) {
			val current = queue.removeFirst()
			for ((dx, dy) in WALK_STEPS) {
				val neighbour = byLayerAndPosition[current.layer]?.get((current.x + dx) to (current.y + dy)) ?: continue
				if (neighbour.mapId in grids) continue
				if (restricted(neighbour) != restricted(current)) continue
				grids[neighbour.mapId] = nextGrid
				queue += neighbour
			}
		}
		nextGrid++
	}
	return grids
}

private fun restricted(tile: GameMap) = tile.access.type == MapAccessType.RESTRICTED

/** The four 4-neighbour steps of a walk on one layer. */
private val WALK_STEPS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
