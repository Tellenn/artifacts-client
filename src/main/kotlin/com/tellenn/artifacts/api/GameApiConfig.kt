package com.tellenn.artifacts.api

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Connection settings for the ArtifactsMMO game API.
 * Bound from `artifa.game-api.*` in application.yaml.
 */
@ConfigurationProperties(prefix = "artifa.game-api")
data class GameApiConfig(
	val baseUrl: String = "https://api.artifactsmmo.com",
	/** Account token; never log or expose this via the report API. */
	val token: String = "",
	/**
	 * Padded onto every server-reported cooldown expiration before the per-character
	 * timegate releases, absorbing clock skew between us and the game server.
	 */
	val cooldownSafetyMargin: Duration = Duration.ofMillis(250),
)
