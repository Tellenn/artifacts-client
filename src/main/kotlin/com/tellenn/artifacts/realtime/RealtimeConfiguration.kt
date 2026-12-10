package com.tellenn.artifacts.realtime

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import com.tellenn.artifacts.world.WorldGraphProvider
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Wires the realtime configuration and CIO websocket transport. */
@Configuration
@EnableConfigurationProperties(RealtimeConfig::class)
class RealtimeConfiguration {

	@Bean(destroyMethod = "close")
	fun realtimeTransport(config: RealtimeConfig): RealtimeTransport = KtorRealtimeTransport(config.baseUrl)

	/** Lifecycle-owned service: the boot routine starts it after the character loops. */
	@Bean(destroyMethod = "close")
	fun worldListener(
		config: RealtimeConfig,
		gameApiConfig: GameApiConfig,
		gameApi: GameApi,
		transport: RealtimeTransport,
		store: WorldEventStore,
		activeEvents: ActiveEventState,
		snapshots: CharacterSnapshotStore,
		world: WorldGraphProvider,
		metrics: ArtifactsClientMetrics,
	): WorldListener = WorldListener(
		config,
		gameApiConfig,
		ActiveEventSource { gameApi.docs.events.active() },
		transport,
		store,
		activeEvents,
		snapshots,
		world,
		metrics = metrics,
	)
}
