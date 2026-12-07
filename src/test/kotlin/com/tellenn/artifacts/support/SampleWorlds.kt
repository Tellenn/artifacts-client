package com.tellenn.artifacts.support

import com.tellenn.artifacts.world.WorldGraph
import com.tellenn.artifacts.world.WorldGraphProvider

/** Test fixture: a [WorldGraphProvider] serving one fixed graph. */
class FakeWorldGraph(private val graph: WorldGraph) : WorldGraphProvider {
	override suspend fun world(): WorldGraph = graph
	override suspend fun refresh(): WorldGraph = graph
}

/** A provider with an empty world — for tests that don't plan routes. */
fun emptyWorld(): WorldGraphProvider = FakeWorldGraph(WorldGraph(emptyList(), emptyMap()))
