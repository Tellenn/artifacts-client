package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.allPages
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.map.MapTransition
import com.tellenn.artifacts.world.WorldGraph
import com.tellenn.artifacts.world.WorldGraphProvider
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.serializer
import org.springframework.stereotype.Service
import kotlin.math.abs

/** One leg of a planned route. */
sealed interface RouteLeg {

	/** Walk to [destination]: one move action — the game pathfinds within the walkable grid. */
	data class Walk(val destination: GameMap) : RouteLeg

	/** Go through the transition hosted on [through], landing on [to]. */
	data class Through(val through: GameMap, val to: MapTransition) : RouteLeg
}

/**
 * The world exposes no tile matching the requested content type and/or code,
 * so the character cannot move there — typically an event-only resource whose
 * window closed (no tiles until it returns). Typed so a caller can defer the
 * work that needs the content instead of failing its whole pass; the message
 * stays the plain one the logs and the ERROR objective show.
 */
class NoContentTilesException(
	/** The requested content type, when the lookup filtered by one. */
	val contentType: MapContentType?,
	/** The requested content code, when the lookup filtered by one. */
	val contentCode: String?,
) : IllegalStateException(
	"The world exposes no tiles (" +
		listOfNotNull(
			contentType?.let { "content_type=${it.queryValue()}" },
			contentCode?.let { "content_code=$it" },
		).joinToString(", ") +
		"); cannot move.",
)

/**
 * High-level movement: callers say where they want a character to be, and this
 * service resolves the destination and paces the API calls. It sits on top of
 * the raw API client so the pilot loops never deal with tiles-by-hand.
 *
 * Every entry point takes the character's current data as given (the caller
 * owns data freshness) and returns the character's post-move data — the same
 * snapshot untouched when no move was needed.
 *
 * Routing model, pinned from https://docs.artifactsmmo.com/concepts/maps_and_movement/ :
 * a move is A*-pathed by the game within one walkable grid, and transitions
 * are the only links between grids. Routes are planned over the pre-rendered
 * world graph ([WorldGraphProvider] — tiles and their walkable grids,
 * persisted in Mongo, rendered once per world sync): the grid connectivity
 * (a → b, b → c, c → d) and the shortest chain between every pair of grids
 * are pre-rendered in the graph, so planning is a lookup plus a
 * nearest-entrance pick per hop. A walk is only ever emitted within one
 * grid, so a planned route cannot hit 595 "No path available" for the
 * position it was planned from — same-layer or not, wrong grids are
 * unreachable by construction. A snapshot that went stale (the character
 * moved outside this client) breaks exactly that assumption, so every
 * move pins its destination map id and a 490/595/596 refusal re-reads the
 * character and re-plans once (see [reroutedOnDrift]).
 */
@Service
class MovementService(
	private val gameApi: GameApi,
	private val world: WorldGraphProvider,
	/**
	 * Teleport stock for travel decisions. The inert [ConsumableCatalog.Empty]
	 * keeps movement working (it just walks) where travel isn't the subject;
	 * the catalog-backed source is the production bean.
	 */
	private val consumables: ConsumableCatalog = ConsumableCatalog.Empty,
) {

	/**
	 * Move to the nearest tile hosting [contentType] (optionally one whose
	 * content code is [contentCode]), preferring tiles on the character's
	 * current layer. A cross-layer destination is routed through the world
	 * graph's transitions when it is known (see [moveTo]).
	 */
	suspend fun moveToNearest(
		character: Character,
		contentType: MapContentType,
		contentCode: String? = null,
	): Character = moveTo(character, nearestTile(character, contentType, contentCode))

	/**
	 * Move to the nearest tile whose content code is [contentCode], whatever
	 * hosts it (monster, resource, NPC, …) — the game resolves the type, so the
	 * caller doesn't have to.
	 */
	suspend fun moveToNearest(character: Character, contentCode: String): Character =
		moveTo(character, nearestTile(character, contentCode = contentCode))

	/**
	 * Move to the nearest **available** bank: bank tiles ordered like
	 * [nearestTile] (the character's layer first, then distance) and filtered
	 * by what their access conditions ask for. Conditions the character
	 * snapshot can answer are checked locally ([conditionsMet] — gold and
	 * carried items); the rest are left to the game, and a bank it refuses
	 * with 496 "Conditions not met" is skipped for the next candidate.
	 * Fails loudly when no bank can be entered.
	 */
	suspend fun moveToNearestAvailableBank(character: Character): Character {
		val banks = allTiles(MapContentType.BANK, null)
			.sortedWith(
				compareBy({ it.layer != character.layer }, { abs(it.x - character.x) + abs(it.y - character.y) }),
			)
		check(banks.isNotEmpty()) { "The world exposes no bank tiles; cannot bank." }
		val refusals = mutableListOf<String>()
		for (bank in banks) {
			if (conditionsMet(character, bank.access.conditions) == false) {
				refusals += "${bank.name} (${bank.x},${bank.y}): access conditions not met"
				continue
			}
			try {
				return moveTo(character, bank)
			} catch (refused: GameApiException) {
				if (refused.statusCode != CONDITIONS_NOT_MET) throw refused
				refusals += "${bank.name} (${bank.x},${bank.y}): ${refused.message}"
			}
		}
		error("No bank is available to \"${character.name}\": ${refusals.joinToString("; ")}")
	}

	/**
	 * Move to [tile]. A no-op returning the snapshot when the character is
	 * already parked on it.
	 *
	 * A destination in another walkable grid is reached by a planned route
	 * (walk to the entrance, transition, walk again): one move action is
	 * A*-pathed within a single grid, so the direct cross-layer move would be
	 * refused with 595 "No path available to the destination map". A tile the
	 * world graph does not know cannot be planned and is left to the game.
	 *
	 * A move the game still refuses with 490/595/596 means the character's real
	 * position drifted from the given snapshot (manual play, another
	 * client): it is re-read live and the route re-planned once (see
	 * [reroutedOnDrift]).
	 *
	 * A carried teleport potion that strictly saves time is drunk first (see
	 * [bestTeleport]) and the rest of the way is walked on foot; otherwise
	 * this is one move action when the target shares the character's grid.
	 */
	suspend fun moveTo(character: Character, tile: GameMap): Character {
		if (character.mapId == tile.mapId && character.x == tile.x && character.y == tile.y) {
			return character
		}
		val teleport = bestTeleport(character, tile)
		if (teleport != null) {
			val landed = gameApi.actions.characters.use(character.name, teleport.code, quantity = 1).character
			return travelOnFoot(landed, tile)
		}
		return reroutedOnDrift(character, tile) { from ->
			if (crossesGrids(from, tile)) travelOnFoot(from, tile) else walk(from, tile)
		}
	}

	/**
	 * Whether reaching [tile] from [character] crosses walkable grids: both
	 * tiles are known to the world graph and sit in different grids (another
	 * layer is always another grid). Transitions are the only links between
	 * grids, so such a destination needs a planned route. An unknown or
	 * blocked tile cannot be planned and is left to the game.
	 */
	private suspend fun crossesGrids(character: Character, tile: GameMap): Boolean {
		val graph = world.world()
		val from = graph.grid(character.mapId)?.takeIf { it >= 0 } ?: return false
		val to = graph.grid(tile.mapId)?.takeIf { it >= 0 } ?: return false
		return from != to
	}

	/**
	 * One move action to [tile] — the raw step, without any teleport
	 * consideration. The destination's map id is always sent: a bare (x, y)
	 * is resolved by the game against the character's *live* layer, so a
	 * snapshot whose layer went stale (manual play, another client) would
	 * silently retarget the move — onto a blocked tile of another layer,
	 * the game's 596.
	 */
	private suspend fun walk(character: Character, tile: GameMap): Character {
		if (character.mapId == tile.mapId && character.x == tile.x && character.y == tile.y) {
			return character
		}
		return gameApi.actions.characters
			.move(character.name, x = tile.x, y = tile.y, mapId = tile.mapId)
			.character
	}

	/**
	 * Execute the transition hosted on the character's current tile (cave,
	 * dungeon, interior — see the tile's `interactions.transition`). Guards
	 * against a tile without a transition using live tile data, not the
	 * snapshot, so the check is exact; access conditions (gold, items) are
	 * left for the game to enforce.
	 */
	suspend fun transition(character: Character): Character {
		val tile = tile(character.mapId)
		checkNotNull(tile.interactions.transition) {
			"The tile \"${tile.name}\" (${character.layer} ${character.x},${character.y}) hosts no transition."
		}
		return gameApi.actions.characters.transition(character.name).character
	}

	/**
	 * Travel from [character] to [target], executing whatever the route needs:
	 * nothing when already there, one walk when the game can path it, or a
	 * chain of walks and transitions across disconnected grids. Returns the
	 * character's post-travel data.
	 *
	 * A move the game refuses with 490/595/596 means the character's real
	 * position drifted from the given snapshot (manual play, another
	 * client): it is re-read live and the route re-planned once (see
	 * [reroutedOnDrift]). A 490 ends the move outright — the game just
	 * answered with the destination as the character's real position.
	 *
	 * A carried teleport potion that strictly saves time is drunk first (see
	 * [bestTeleport]); the rest of the way is walked on foot.
	 */
	suspend fun travelTo(character: Character, target: GameMap): Character {
		val teleport = bestTeleport(character, target)
		if (teleport != null) {
			val landed = gameApi.actions.characters.use(character.name, teleport.code, quantity = 1).character
			return travelOnFoot(landed, target)
		}
		return reroutedOnDrift(character, target) { from -> travelOnFoot(from, target) }
	}

	/**
	 * Run one on-foot [route] from [character], recovering once from a
	 * position drift: a move the game refuses with 490 (already at the
	 * destination), 595 (no path) or 596 (map blocked) despite a plan that
	 * looked sane means the character actually stands elsewhere than the
	 * caller's snapshot says. The character is re-read live — refreshing the
	 * shared snapshot store — and the route re-planned from where it really
	 * is. A 490 is even kinder: the game answered with the destination
	 * itself, so when the live read confirms the character stands there the
	 * move ends on that live state, repaired. A refusal from a position
	 * that did not drift, or a second refusal after the re-plan, fails
	 * loudly: the destination is genuinely unreachable, not drifted to.
	 */
	private suspend fun reroutedOnDrift(
		character: Character,
		tile: GameMap,
		route: suspend (Character) -> Character,
	): Character = try {
		route(character)
	} catch (refused: GameApiException) {
		if (refused.statusCode !in MOVE_DRIFT_REFUSALS) throw refused
		val live = gameApi.docs.characters.refresh(character.name)
		// "Already at the destination": the game answered with the
		// character's real position — it stands on the tile it was told to
		// walk to. The snapshot was stale; the live read proves it and
		// repairs the store, and the move ends on the live state.
		if (refused.statusCode == ALREADY_THERE &&
			live.mapId == tile.mapId && live.x == tile.x && live.y == tile.y
		) {
			return live
		}
		if (live.mapId == character.mapId && live.x == character.x && live.y == character.y) throw refused
		route(live)
	}

	/** Execute the on-foot route from [character] to [target] (no teleport consideration). */
	private suspend fun travelOnFoot(character: Character, target: GameMap): Character {
		var current = character
		for (leg in planRoute(character, target)) {
			current = when (leg) {
				is RouteLeg.Walk -> walk(current, leg.destination)
				is RouteLeg.Through -> transition(current)
			}
		}
		return current
	}

	/**
	 * The chain of walkable grids between the character's tile and the
	 * target's — e.g. `[a, b, c, d]` means "to go from grid a to grid d, pass
	 * through b and c". A single element when both tiles share one grid.
	 * Fails loudly when either tile is blocked/unknown or the grids are not
	 * connected.
	 */
	suspend fun planGridRoute(character: Character, target: GameMap): List<Int> {
		val graph = world.world()
		val fromGrid = tileGrid(graph, character.mapId, "from", character.x, character.y)
		val toGrid = tileGrid(graph, target.mapId, "to", target.x, target.y)
		return checkNotNull(gridChain(graph, character, target, fromGrid, toGrid)) {
			"No route from map ${character.mapId} (${character.x},${character.y}, grid $fromGrid) " +
				"to map ${target.mapId} (${target.x},${target.y}, grid $toGrid): " +
				"no chain of the ${graph.transitions.size} world transitions connects these grids."
		}
	}

	/**
	 * Plan (without executing) how to get from [character] to [target]:
	 * no legs when already there; a single walk when both tiles share one
	 * walkable grid (the game's pathfinder sees the same obstacles we do);
	 * otherwise the pre-rendered grid chain, walk to grid → through the
	 * transition → repeat, ending with a walk to the target. Fails loudly
	 * when the target is blocked or the grids are not connected.
	 */
	suspend fun planRoute(character: Character, target: GameMap): List<RouteLeg> {
		if (character.mapId == target.mapId) return emptyList()
		val graph = world.world()
		val fromGrid = tileGrid(graph, character.mapId, "from", character.x, character.y)
		val toGrid = tileGrid(graph, target.mapId, "to", target.x, target.y)
		if (fromGrid == toGrid) return listOf(RouteLeg.Walk(target))
		return planThroughTransitions(graph, character, target, fromGrid, toGrid)
	}

	/**
	 * Walk the pre-rendered grid chain ([WorldGraph.gridPath] — already the
	 * fewest hops): for each grid-to-grid hop, the nearest entrance connects
	 * the two grids in the chain gets a `Walk` + `Through` pair. Every walk
	 * stays within one grid and every landing matches the chain, so the plan
	 * is exact; the final walk to the target cannot fail.
	 */
	private fun planThroughTransitions(
		graph: WorldGraph,
		character: Character,
		target: GameMap,
		fromGrid: Int,
		toGrid: Int,
	): List<RouteLeg> {
		val chain = checkNotNull(gridChain(graph, character, target, fromGrid, toGrid)) {
			"No route from map ${character.mapId} (${character.x},${character.y}, grid $fromGrid) " +
				"to map ${target.mapId} (${target.x},${target.y}, grid $toGrid): " +
				"no chain of the ${graph.transitions.size} world transitions connects these grids."
		}

		val legs = mutableListOf<RouteLeg>()
		var standing = Standing(character.mapId, character.x, character.y, fromGrid)
		for (index in 1 until chain.size) {
			val nextGrid = chain[index]
			val entrances = graph.transitions
				.filter { grid ->
					graph.grid(grid.mapId) == standing.grid &&
						graph.grid(checkNotNull(grid.interactions.transition).mapId) == nextGrid
				}
				.sortedBy { entrance -> abs(entrance.x - standing.x) + abs(entrance.y - standing.y) }
			val entrance = checkNotNull(entrances.firstOrNull()) {
				"The grid chain says grid $nextGrid is reachable from grid ${standing.grid}, but no transition connects them — inconsistent world graph; refresh it."
			}
			val hop = checkNotNull(entrance.interactions.transition)
			legs += listOf(RouteLeg.Walk(entrance), RouteLeg.Through(entrance, hop))
			standing = Standing(hop.mapId, hop.x, hop.y, nextGrid)
		}
		return legs + RouteLeg.Walk(target)
	}

	/** The pre-rendered grid chain between two walkable grids, null when unreachable. */
	private fun gridChain(
		graph: WorldGraph,
		character: Character,
		target: GameMap,
		fromGrid: Int,
		toGrid: Int,
	): List<Int>? = graph.gridPath(fromGrid, toGrid)

	/** The walkable grid of a tile — loud failure when blocked or unknown. */
	private fun tileGrid(graph: WorldGraph, mapId: Int, role: String, x: Int, y: Int): Int =
		graph.grid(mapId)?.takeIf { it >= 0 }
			?: error(
				"Cannot plan $role map $mapId ($x,$y): the tile is blocked or not in the local world graph — refresh the world store.",
			)

	/** A place to stand: tile identity plus position and grid, enough to plan moves. */
	private data class Standing(val mapId: Int, val x: Int, val y: Int, val grid: Int)

	/** A carried teleport potion worth drinking: the item [code] and the seconds the whole detour costs. */
	private data class TeleportOption(val code: String, val seconds: Int)

	/**
	 * The cheapest carried teleport potion whose detour strictly beats
	 * walking to [target], or null when walking is as fast (or no potion
	 * helps).
	 *
	 * Cost model, from the game's cooldowns: a walked cell and a transition
	 * each cost [SECONDS_PER_MAP], using the potion costs [USE_ITEM_SECONDS].
	 * A teleport's destination is its item's `teleport` effect value (a map
	 * id, resolved against the world graph), and the walk from there to the
	 * target is planned like any route. When the target is unreachable on
	 * foot, any potion that reaches it wins.
	 *
	 * Only the inventory is considered: an equipped utility potion is a
	 * combat loadout, not travel stock.
	 */
	private suspend fun bestTeleport(character: Character, target: GameMap): TeleportOption? {
		if (character.mapId == target.mapId) return null
		if (character.inventory.none { it.isOccupied }) return null
		val catalog = consumables.teleportPotions()
		val carried = character.inventory.filter { it.isOccupied }.mapNotNull { catalog[it.code] }
		if (carried.isEmpty()) return null
		val graph = world.world()
		val walking = routeSecondsOrNull(character, target) ?: Int.MAX_VALUE
		return carried.mapNotNull { potion ->
			if (conditionsMet(character, potion.item.conditions) == false) return@mapNotNull null
			val destination = graph.tilesById[potion.destinationMapId] ?: return@mapNotNull null
			val landing = character.copy(
				mapId = destination.mapId,
				x = destination.x,
				y = destination.y,
				layer = destination.layer,
			)
			val rest = routeSecondsOrNull(landing, target) ?: return@mapNotNull null
			TeleportOption(potion.item.code, USE_ITEM_SECONDS + rest)
		}.minByOrNull { it.seconds }?.takeIf { it.seconds < walking }
	}

	/**
	 * The on-foot cost of reaching [target] from [character], in seconds, or
	 * null when no route exists: [SECONDS_PER_MAP] per walked cell and per
	 * transition, over the exact walk distances of the world graph.
	 */
	private suspend fun routeSecondsOrNull(character: Character, target: GameMap): Int? {
		val graph = world.world()
		val legs = try {
			planRoute(character, target)
		} catch (unreachable: IllegalStateException) {
			return null
		}
		var standing = character
		var maps = 0
		for (leg in legs) {
			when (leg) {
				is RouteLeg.Walk -> {
					maps += graph.walkDistance(standing.mapId, leg.destination.mapId) ?: return null
					standing = standing.copy(
						mapId = leg.destination.mapId,
						x = leg.destination.x,
						y = leg.destination.y,
						layer = leg.destination.layer,
					)
				}
				is RouteLeg.Through -> {
					maps += 1
					standing = standing.copy(mapId = leg.to.mapId, x = leg.to.x, y = leg.to.y, layer = leg.to.layer)
				}
			}
		}
		return maps * SECONDS_PER_MAP
	}

	/**
	 * Nearest tile hosting [contentType] and/or [contentCode] (at least one
	 * given), preferring the character's current layer.
	 */
	suspend fun nearestTile(
		character: Character,
		contentType: MapContentType? = null,
		contentCode: String? = null,
	): GameMap {
		if (contentType == null && contentCode == null) {
			error("A tile lookup needs a content type and/or a content code; bare nearest-tile is meaningless (and would fetch the whole world).")
		}
		val tiles = allTiles(contentType, contentCode)
		if (tiles.isEmpty()) throw NoContentTilesException(contentType, contentCode)

		val sameLayer = tiles.filter { it.layer == character.layer }
		val candidates = if (sameLayer.isNotEmpty()) sameLayer else tiles
		return checkNotNull(
			candidates.minByOrNull { tile -> abs(tile.x - character.x) + abs(tile.y - character.y) },
		)
	}

	/**
	 * One tile by map id: the local world graph when it is synced, the API
	 * otherwise. The graph is kept current with websocket event map changes.
	 */
	suspend fun tile(mapId: Int): GameMap =
		world.world().tilesById[mapId] ?: gameApi.docs.maps.getById(mapId)

	/** All world tiles matching the given filters (at least one). */
	private suspend fun allTiles(contentType: MapContentType?, contentCode: String?): List<GameMap> {
		val local = world.world().tilesById.values
		if (local.isNotEmpty()) {
			return local.filter { tile ->
				(contentType == null || tile.interactions.content?.type == contentType) &&
					(contentCode == null || tile.interactions.content?.code == contentCode)
			}
		}
		// Not synced yet: ask the API, following /maps pagination.
		return allPages { page, size ->
			gameApi.docs.maps.getAll(contentType = contentType, contentCode = contentCode, page = page, size = size)
		}
	}
}

/** The wire value of an enum member (its @SerialName), as the game API expects it. */
@OptIn(ExperimentalSerializationApi::class)
private inline fun <reified T : Enum<T>> T.queryValue(): String =
	serializer<T>().descriptor.getElementName(ordinal)

/** The game's "conditions not met" status (map access, transitions, item usage). */
private const val CONDITIONS_NOT_MET = 496

/** The game's "no path available to the destination map" status. */
private const val NO_PATH = 595

/** The game's "the map is blocked and cannot be accessed" status. */
private const val MAP_BLOCKED = 596

/**
 * The game's "the character is already at the destination" status: the
 * character's real position answers the very move it was asked to make —
 * the purest drift signal there is, and the cheapest to recover from (the
 * character is where it was told to go).
 */
private const val ALREADY_THERE = 490

/**
 * Move refusals that mean the character's real position drifted from the
 * caller's snapshot: the plan was sane for where we thought it stood, and
 * the game contradicts it for where it actually stands. The 490 half is
 * answered with the destination itself, so its recovery ends the move on
 * the live read instead of re-planning (see reroutedOnDrift).
 */
private val MOVE_DRIFT_REFUSALS = setOf(NO_PATH, MAP_BLOCKED, ALREADY_THERE)

/** The game's movement cooldown: 5 seconds per map travelled (one cell or one transition). */
private const val SECONDS_PER_MAP = 5

/** The game's default action cooldown, paid by one item use (drinking a teleport potion). */
private const val USE_ITEM_SECONDS = 3
