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

	@Bean
	fun gameApi(
		config: GameApiConfig,
		errorRecorder: ApiErrorRecorder,
		interrupts: InterruptFlag,
		metrics: ApiCallMetrics,
		catalog: CatalogCache,
		snapshots: CharacterSnapshotStore,
	): GameApi = GameApi(config, errorRecorder, interrupts, metrics, catalog, snapshots)
}
