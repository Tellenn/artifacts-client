package com.tellenn.artifacts.report

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * The header allowance indicator's settings, bound from
 * `artifacts-client.report.rate-limit.*` in application.yaml.
 */
@ConfigurationProperties(prefix = "artifacts-client.report.rate-limit")
data class RateLimitConfig(
	/**
	 * The refresh cadence: the front polls at most this often, a snapshot older
	 * than this is stale, and the fallback upstream read is coalesced to it.
	 */
	val refreshInterval: Duration = Duration.ofMinutes(1),
)
