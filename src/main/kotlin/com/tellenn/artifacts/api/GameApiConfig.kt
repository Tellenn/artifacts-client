package com.tellenn.artifacts.api

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Connection settings for the ArtifactsMMO game API.
 * Bound from `artifacts-client.game-api.*` in application.yaml.
 */
@ConfigurationProperties(prefix = "artifacts-client.game-api")
data class GameApiConfig(
	val baseUrl: String = "https://api.artifactsmmo.com",
	/** Account token; never log or expose this via the report API. */
	val token: String = "",
	/**
	 * Padded onto every server-reported cooldown expiration before the per-character
	 * timegate releases, absorbing clock skew between us and the game server.
	 */
	val cooldownSafetyMargin: Duration = Duration.ofMillis(250),
	/**
	 * How many times a 429 is retried after waiting for the rate-limit window to
	 * reset, before the call fails (the job loop retries it later).
	 */
	val rateLimitRetries: Int = 3,
	/**
	 * Upper bound on a single rate-limit wait: a window resetting further away is
	 * re-checked after this instead of parking a character loop for hours.
	 */
	val rateLimitMaxWait: Duration = Duration.ofMinutes(5),
)
