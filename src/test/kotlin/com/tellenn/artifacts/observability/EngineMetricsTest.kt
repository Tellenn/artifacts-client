package com.tellenn.artifacts.observability

import com.tellenn.artifacts.engine.CharacterManager
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.pilot.ManualTaskService
import com.tellenn.artifacts.realtime.ActiveEventState
import com.tellenn.artifacts.realtime.WorldListener
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import kotlin.test.Test
import kotlin.test.assertEquals

class EngineMetricsTest {

	@Test
	fun `gauges read the engine state live`() {
		val registry = SimpleMeterRegistry()
		val manager = CharacterManager()
		val manual = mock(ManualTaskService::class.java)
		val activeEvents = ActiveEventState()
		val listener = mock(WorldListener::class.java)
		val bus = InterCharacterBus()
		doReturn(3).`when`(manual).pendingCount()
		doReturn(true).`when`(listener).isRunning
		try {
			EngineMetrics(registry, manager, manual, activeEvents, listener, bus)

			assertEquals(0.0, registry.get("artifacts.client.loops.running").gauge().value(), "no loop is running yet")
			assertEquals(0.0, registry.get("artifacts.client.loop.running").tag("character", "Tellenn").gauge().value())
			assertEquals(3.0, registry.get("artifacts.client.manual.queue.depth").gauge().value())
			assertEquals(0.0, registry.get("artifacts.client.world.events.active").gauge().value())
			assertEquals(1.0, registry.get("artifacts.client.world.listener.running").gauge().value())
			assertEquals(0.0, registry.get("artifacts.client.workqueue.chunks").tag("state", "open").gauge().value())
		} finally {
			manager.close()
		}
	}
}
