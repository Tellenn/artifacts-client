package com.tellenn.artifacts.realtime

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Connection settings for the ArtifactsMMO realtime websocket.
 *
 * The account token deliberately stays in [com.tellenn.artifacts.api.GameApiConfig];
 * both transports use the same credential.
 */
@ConfigurationProperties(prefix = "artifacts-client.realtime")
data class RealtimeConfig(
	val baseUrl: String = "wss://realtime.artifactsmmo.com",
	val subscriptions: List<String> = DEFAULT_SUBSCRIPTIONS,
	val enabled: Boolean = false,
) {
	companion object {
		val DEFAULT_SUBSCRIPTIONS: List<String> = listOf(
			"event_spawn",
			"event_removed",
			"announcement",
			"version",
			"account_log",
		)
	}
}
