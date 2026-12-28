package com.tellenn.artifacts.observability

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Settings of the Discord webhook alerter, bound from
 * `artifacts-client.alerts.discord.*` in application.yaml.
 *
 * The alerter is deliberately inert unless a destination is set: the webhook
 * URL or the bot token + user ID pair each embed a Discord secret and come
 * from the environment (`DISCORD_WEBHOOK_URL`, `DISCORD_BOT_TOKEN` +
 * `DISCORD_DM_USER_ID`), the same pattern as the game API token.
 */
@ConfigurationProperties(prefix = "artifacts-client.alerts.discord")
data class DiscordAlertConfig(
	/** Discord webhook to POST alerts to; blank (default) keeps the alerter inert. */
	val webhookUrl: String = "",
	/**
	 * Bot token for direct-message delivery (`DISCORD_BOT_TOKEN`), used with
	 * [dmUserId]. This is a full bot account credential — never log or expose
	 * it; it only ever travels in the Authorization header.
	 */
	val botToken: String = "",
	/**
	 * Discord user ID to DM (`DISCORD_DM_USER_ID`). The bot must share a
	 * server with that user, and the user must allow DMs from server members.
	 */
	val dmUserId: String = "",
	/**
	 * Deduplication window: one failure per method+path+status is reported per
	 * window, the repeats are counted silently into the next alert.
	 */
	val dedupWindow: Duration = Duration.ofMinutes(5),
	/**
	 * Statuses expected during normal play (the game's timegate answers). They
	 * are never reported one by one — only as a burst, once [burstThreshold]
	 * of them land inside one window.
	 */
	val quietStatuses: List<Int> = listOf(429, 499),
	/** Occurrences of a quiet status inside one window that trigger a single burst alert. */
	val burstThreshold: Int = 10,
	/** Global ceiling on alert decisions per rolling minute, whatever the keys. */
	val maxPerMinute: Int = 5,
)
