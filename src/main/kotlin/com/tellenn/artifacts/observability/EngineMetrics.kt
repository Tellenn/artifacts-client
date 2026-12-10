package com.tellenn.artifacts.observability

import com.tellenn.artifacts.engine.CharacterManager
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.pilot.ManualTaskService
import com.tellenn.artifacts.realtime.ActiveEventState
import com.tellenn.artifacts.realtime.WorldListener
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component

/**
 * Live gauges (roadmap #20): the engine state that only exists while the app
 * runs, bound once at startup to the singletons that own it. Gauges are read
 * at scrape time, so each one observes its owner live instead of pushing
 * values, and every label is bounded (the roster is fixed, chunk state has two
 * values).
 */
@Component
class EngineMetrics(
	registry: MeterRegistry,
	manager: CharacterManager,
	manualTasks: ManualTaskService,
	activeEvents: ActiveEventState,
	listener: WorldListener,
	bus: InterCharacterBus,
) {

	init {
		Gauge.builder("artifacts.client.loops.running", manager) { it.runningCharacters.size.toDouble() }
			.description("Character control loops currently running")
			.register(registry)
		CharacterRoster.all.forEach { definition ->
			Gauge.builder("artifacts.client.loop.running", manager) { if (it.isRunning(definition.name)) 1.0 else 0.0 }
				.description("1 while this character's control loop runs")
				.tag("character", definition.name)
				.register(registry)
		}
		Gauge.builder("artifacts.client.manual.queue.depth", manualTasks) { it.pendingCount().toDouble() }
			.description("Manual orders waiting for a runner")
			.register(registry)
		Gauge.builder("artifacts.client.world.events.active", activeEvents) { it.activeCount().toDouble() }
			.description("World events currently active")
			.register(registry)
		Gauge.builder("artifacts.client.world.listener.running", listener) { if (it.isRunning) 1.0 else 0.0 }
			.description("1 while the world websocket listener runs")
			.register(registry)
		ChunkState.entries.forEach { state ->
			Gauge.builder("artifacts.client.workqueue.chunks", bus) { it.queue().count { chunk -> chunk.state == state }.toDouble() }
				.description("Work-queue chunks by state")
				.tag("state", state.name.lowercase())
				.register(registry)
		}
	}
}
