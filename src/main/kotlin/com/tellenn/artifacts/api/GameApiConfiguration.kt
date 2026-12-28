package com.tellenn.artifacts.api

import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.realtime.CharacterSnapshotStore
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Wires the game API client as a Spring bean from `artifacts-client.game-api.*` config. */
@Configuration
@EnableConfigurationProperties(GameApiConfig::class)
class GameApiConfiguration {

	/** One shared instance: the engine requests interrupts, the timegate honours them. */
	@Bean
	fun interruptFlag(): InterruptFlag = InterruptFlag()

	/** One shared clock: the pacer, the timegates and the header indicator all compute on the server's timeline. */
	@Bean
	fun serverClock(): ServerClock = ServerClock()

	/** One shared allowance snapshot: every game response feeds it, the report API reads it (roadmap #24). */
	@Bean
	fun rateLimitTracker(): RateLimitTracker = RateLimitTracker()

	@Bean
	fun gameApi(
		config: GameApiConfig,
		/** Every recorder bean (Mongo error log, Discord alerter, …), fanned out by the composite. */
		errorRecorders: List<ApiErrorRecorder>,
		interrupts: InterruptFlag,
		metrics: ApiCallMetrics,
		catalog: CatalogCache,
		snapshots: CharacterSnapshotStore,
		clock: ServerClock,
		tracker: RateLimitTracker,
	): GameApi = GameApi(
		config,
		ApiErrorRecorder.of(errorRecorders),
		interrupts,
		metrics,
		catalog,
		snapshots,
		clock,
		tracker,
	)
}
