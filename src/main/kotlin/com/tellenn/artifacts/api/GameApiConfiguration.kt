package com.tellenn.artifacts.api

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Wires the game API client as a Spring bean from `artifa.game-api.*` config. */
@Configuration
@EnableConfigurationProperties(GameApiConfig::class)
class GameApiConfiguration {

	@Bean
	fun gameApi(config: GameApiConfig): GameApi = GameApi(config)
}
