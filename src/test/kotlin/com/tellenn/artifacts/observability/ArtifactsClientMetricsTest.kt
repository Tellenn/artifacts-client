package com.tellenn.artifacts.observability

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class ArtifactsClientMetricsTest {

	private val registry = SimpleMeterRegistry()
	private val metrics = ArtifactsClientMetrics(registry)

	@Test
	fun `API calls record a timer tagged by method and outcome`() {
		metrics.record("GET", "items", "success", Duration.ofMillis(25))
		metrics.record("GET", "items", "success", Duration.ofMillis(15))
		metrics.record("POST", "action/gathering", "error", Duration.ofMillis(50))

		val success = registry.get("artifacts.client.api.calls").tag("method", "GET").tag("route", "items").tag("outcome", "success").timer()
		assertEquals(2, success.count())
		assertEquals(40.0, success.totalTime(TimeUnit.MILLISECONDS), 0.001)
		assertEquals(1, registry.get("artifacts.client.api.calls").tag("method", "POST").tag("route", "action/gathering").tag("outcome", "error").timer().count())
	}

	@Test
	fun `passes record character, kind and outcome`() {
		metrics.pass("Tellenn", "job", "done", 30.seconds)
		metrics.pass("Tellenn", "job", "failed", 5.seconds)
		metrics.pass("Cloud", "raid", "done", 10.seconds)

		assertEquals(
			1,
			registry.get("artifacts.client.pass.duration")
				.tag("character", "Tellenn").tag("kind", "job").tag("outcome", "failed").timer().count(),
		)
		assertEquals(1, registry.get("artifacts.client.pass.duration").tag("kind", "raid").timer().count())
	}

	@Test
	fun `manual orders record their kind and outcome`() {
		metrics.manualOrder("gather", "done", 2.seconds)

		val timer = registry.get("artifacts.client.manual.order.duration").tag("order", "gather").tag("outcome", "done").timer()
		assertEquals(1, timer.count())
	}

	@Test
	fun `combat and world counters accumulate by tag`() {
		metrics.combatFight("win", "solo")
		metrics.combatFight("win", "solo")
		metrics.combatFight("loss", "raid")
		metrics.worldEvent("event_spawn")
		metrics.worldReconnect()

		assertEquals(2.0, registry.get("artifacts.client.combat.fights").tag("result", "win").tag("mode", "solo").counter().count())
		assertEquals(1.0, registry.get("artifacts.client.combat.fights").tag("result", "loss").tag("mode", "raid").counter().count())
		assertEquals(1.0, registry.get("artifacts.client.world.events").tag("type", "event_spawn").counter().count())
		assertEquals(1.0, registry.get("artifacts.client.world.reconnects").counter().count())
	}

	@Test
	fun `the no-op instance records nothing and never throws`() {
		ArtifactsClientMetrics.NONE.record("GET", "items", "success", Duration.ofMillis(1))
		ArtifactsClientMetrics.NONE.pass("Tellenn", "job", "done", 1.seconds)
		ArtifactsClientMetrics.NONE.combatFight("win", "solo")
	}
}
