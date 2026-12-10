package com.tellenn.artifacts.observability

import com.tellenn.artifacts.api.ApiCallMetrics
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * The engine's operational metrics (roadmap #20), exposed to Prometheus
 * through the actuator: API latency/rate, pass and manual-order durations,
 * combat outcomes and world-event counters.
 *
 * One facade so every call site names a metric the same way and every tag
 * stays bounded-cardinality (roster names, order kinds, outcomes). Timers
 * publish a percentile histogram, so Grafana can chart p95s with
 * `histogram_quantile` instead of only means.
 *
 * [NONE] keeps plain-Kotlin callers (tests, the simulation harness) inert;
 * Spring injects the real registry into the bean.
 */
@Component
class ArtifactsClientMetrics(private val registry: MeterRegistry) : ApiCallMetrics {

	/** One outgoing game API call: latency and rate, by method, route and outcome (`success`, `error`, `rate_limited`, `network`). */
	override fun record(method: String, route: String, outcome: String, duration: Duration) {
		timer(
			"artifacts.client.api.calls",
			"Outgoing game API calls, by method, route and outcome",
			duration.toNanos(),
			"method", method,
			"route", route,
			"outcome", outcome,
		)
	}

	/** One engine pass, by character, kind of pass (`manual`, `raid`, `event`, `group_up`, `endgame`, `job`) and outcome. */
	fun pass(character: String, kind: String, outcome: String, duration: kotlin.time.Duration) {
		timer(
			"artifacts.client.pass.duration",
			"Engine pass duration, by character, kind and outcome",
			duration.inWholeNanoseconds,
			"character", character,
			"kind", kind,
			"outcome", outcome,
		)
	}

	/** One manual order (the mission lane), by order kind and outcome. */
	fun manualOrder(order: String, outcome: String, duration: kotlin.time.Duration) {
		timer(
			"artifacts.client.manual.order.duration",
			"Manual order duration, by order kind and outcome",
			duration.inWholeNanoseconds,
			"order", order,
			"outcome", outcome,
		)
	}

	/** One resolved fight, by result (`win`/`loss`) and mode (`solo`, `group`, `raid`). */
	fun combatFight(result: String, mode: String) {
		counter("artifacts.client.combat.fights", "Resolved fights, by result and mode", "result", result, "mode", mode)
	}

	/** One websocket notification received, by message type. */
	fun worldEvent(type: String) {
		counter("artifacts.client.world.events", "World-listener notifications, by type", "type", type)
	}

	/** One websocket reconnect (a dropped or failed connection). */
	fun worldReconnect() {
		counter("artifacts.client.world.reconnects", "World-listener reconnects")
	}

	private fun timer(name: String, description: String, nanos: Long, vararg tags: String) {
		Timer.builder(name)
			.description(description)
			.tags(*tags)
			.publishPercentileHistogram()
			.register(registry)
			.record(Duration.ofNanos(nanos))
	}

	private fun counter(name: String, description: String, vararg tags: String) {
		Counter.builder(name)
			.description(description)
			.tags(*tags)
			.register(registry)
			.increment()
	}

	companion object {
		/** The inert instance (tests, the simulation harness): meters go to a private registry nobody scrapes. */
		val NONE = ArtifactsClientMetrics(SimpleMeterRegistry())
	}
}
