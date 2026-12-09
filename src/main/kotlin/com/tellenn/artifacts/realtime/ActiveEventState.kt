package com.tellenn.artifacts.realtime

import com.tellenn.artifacts.api.model.event.ActiveEvent
import org.springframework.stereotype.Service

/**
 * In-process derived view of currently active world events. It is rebuilt from
 * `GET /events/active` on every websocket connect, then kept current by the
 * spawn/remove deltas; the persisted feed is never used as a snapshot.
 */
@Service
class ActiveEventState {

	@Volatile
	private var events: Map<String, ActiveEvent> = emptyMap()

	@Synchronized
	fun replaceAll(events: Collection<ActiveEvent>) {
		this.events = events.associateBy(::key)
	}

	@Synchronized
	fun spawn(event: ActiveEvent) {
		events = events + (key(event) to event)
	}

	@Synchronized
	fun remove(event: ActiveEvent) {
		events = events - key(event)
	}

	fun snapshot(): List<ActiveEvent> = events.values.sortedWith(
		compareBy({ it.code }, { it.map.mapId }, { it.map.x }, { it.map.y }),
	)

	/** How many events are active right now — the gauge's read (roadmap #20). */
	fun activeCount(): Int = events.size

	private fun key(event: ActiveEvent): String =
		"${event.code}:${event.map.mapId}:${event.map.x}:${event.map.y}"
}
