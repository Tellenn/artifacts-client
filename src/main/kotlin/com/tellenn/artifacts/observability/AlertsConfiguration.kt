package com.tellenn.artifacts.observability

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Wires the Discord alerter from `artifacts-client.alerts.discord.*` config. */
@Configuration
@EnableConfigurationProperties(DiscordAlertConfig::class)
class AlertsConfiguration {

	/** Lifecycle-owned client; the game API's composite error recorder fans out to it. */
	@Bean(destroyMethod = "close")
	fun discordAlertService(config: DiscordAlertConfig): DiscordAlertService = DiscordAlertService(config)
}
