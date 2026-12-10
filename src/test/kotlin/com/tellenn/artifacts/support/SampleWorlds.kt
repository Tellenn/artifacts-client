package com.tellenn.artifacts.support

import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.world.WorldGraph
import com.tellenn.artifacts.world.WorldGraphProvider

/** Test fixture: a [WorldGraphProvider] serving one fixed graph. */
class FakeWorldGraph(private val graph: WorldGraph) : WorldGraphProvider {
	/** Every map pushed through [upsertAll], in order. */
	val upserted = mutableListOf<GameMap>()

	override suspend fun world(): WorldGraph = graph
	override suspend fun refresh(): WorldGraph = graph
	override suspend fun upsertAll(maps: Collection<GameMap>): WorldGraph {
		upserted += maps
		return graph
	}
}

/** A provider with an empty world — for tests that don't plan routes. */
fun emptyWorld(): WorldGraphProvider = FakeWorldGraph(WorldGraph(emptyList(), emptyMap()))
