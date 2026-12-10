package com.tellenn.artifacts.support

import com.tellenn.artifacts.api.model.event.ActiveEvent
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.MapLayer

/** Minimal valid ActiveEvent fixture for realtime tests. */
fun sampleActiveEvent(
	code: String = "goblin",
	name: String = "Goblin",
	mapId: Int = 1,
	x: Int = 0,
	y: Int = 0,
): ActiveEvent {
	fun map(id: Int, mapX: Int, mapY: Int) = GameMap(
		mapId = id,
		name = "Map $id",
		skin = "grass",
		x = mapX,
		y = mapY,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)
	return ActiveEvent(
		name = name,
		code = code,
		map = map(mapId, x, y),
		previousMap = map(mapId, x, y),
		duration = 300,
		expiration = "2026-12-01T00:05:00Z",
		createdAt = "2026-12-01T00:00:00Z",
	)
}
