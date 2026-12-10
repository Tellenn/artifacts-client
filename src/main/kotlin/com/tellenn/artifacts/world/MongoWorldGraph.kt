package com.tellenn.artifacts.world

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.shared.DataPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.repository.MongoRepository
import org.springframework.stereotype.Service

/** Provides the local world graph for planning: loaded from the store, synced from the game on first need. */
interface WorldGraphProvider {

	/** The current world graph — loaded (or bootstrapped) once, then cached in memory. */
	suspend fun world(): WorldGraph

	/** Re-sync from the game: fetch every tile, re-render grids, persist, swap the cache. */
	suspend fun refresh(): WorldGraph

	/**
	 * Apply map changes (an event spawned or was removed) to the store and the
	 * in-memory graph. Grids are re-rendered because one tile can merge or split
	 * walkable components.
	 */
	suspend fun upsertAll(maps: Collection<GameMap>): WorldGraph
}

/**
 * One world tile as persisted in Mongo: the canonical [GameMap] payload as
 * JSON (kotlinx-serialization — the project's single codec, no Mongo document
 * converters to drift out of sync) plus the pre-rendered walkable grid.
 */
@Document("world_tiles")
class WorldTileRecord {
	@Id
	var mapId: Int = 0
	var payload: String = ""

	/** Walkable grid of the tile; -1 = blocked (never walkable). */
	var grid: Int = -1

	constructor()
	constructor(mapId: Int, payload: String, grid: Int) {
		this.mapId = mapId
		this.payload = payload
		this.grid = grid
	}
}

/** World tiles in the `world_tiles` collection. */
interface WorldTileRepository : MongoRepository<WorldTileRecord, Int>

/**
 * Mongo-backed [WorldGraphProvider] — the pre-rendered world store. Syncing
 * is expensive (the whole `/maps` catalog) so it happens once and is
 * persisted: boots after the first read from Mongo, never from the game.
 * [refresh] re-renders grids and is the deliberate way to pick up world
 * changes (seasonal events can add maps).
 */
@Service
class MongoWorldGraph(
	private val gameApi: GameApi,
	private val tiles: WorldTileRepository,
) : WorldGraphProvider {

	private val json = GameApiHttp.DEFAULT_JSON
	private val mutex = Mutex()

	@Volatile
	private var cache: WorldGraph? = null

	override suspend fun world(): WorldGraph = cache ?: mutex.withLock {
		cache ?: load().also { cache = it }
	}

	override suspend fun refresh(): WorldGraph = mutex.withLock {
		val maps = fetchAllTiles()
		val grids = computeGrids(maps)
		val records = maps.map { map ->
			WorldTileRecord(
				mapId = map.mapId,
				payload = json.encodeToString(GameMap.serializer(), map),
				grid = grids[map.mapId] ?: -1,
			)
		}
		withContext(Dispatchers.IO) {
			tiles.deleteAll()
			tiles.saveAll(records)
		}
		WorldGraph(maps, grids).also { cache = it }
	}

	override suspend fun upsertAll(maps: Collection<GameMap>): WorldGraph {
		if (maps.isEmpty()) return world()
		return mutex.withLock {
			val base = cache?.tilesById?.values?.toList()
				?: withContext(Dispatchers.IO) { tiles.findAll() }
					.map { json.decodeFromString(GameMap.serializer(), it.payload) }
			val merged = (base.associateBy { it.mapId } + maps.associateBy { it.mapId }).values.toList()
			val grids = computeGrids(merged)
			// Every tile is re-persisted: an event tile can change other tiles' grids.
			val records = merged.map { map ->
				WorldTileRecord(
					mapId = map.mapId,
					payload = json.encodeToString(GameMap.serializer(), map),
					grid = grids[map.mapId] ?: -1,
				)
			}
			withContext(Dispatchers.IO) { tiles.saveAll(records) }
			WorldGraph(merged, grids).also { cache = it }
		}
	}

	private suspend fun load(): WorldGraph {
		val records = withContext(Dispatchers.IO) { tiles.findAll() }
		if (records.isEmpty()) return refresh()
		val maps = records.map { json.decodeFromString(GameMap.serializer(), it.payload) }
		return WorldGraph(maps, records.associate { it.mapId to it.grid })
	}

	private suspend fun fetchAllTiles(): List<GameMap> {
		val size = 100
		val first = gameApi.docs.maps.getAll(page = 1, size = size)
		val remaining = (2..first.pages).flatMap { page ->
			gameApi.docs.maps.getAll(page = page, size = size).data
		}
		return first.data + remaining
	}
}
