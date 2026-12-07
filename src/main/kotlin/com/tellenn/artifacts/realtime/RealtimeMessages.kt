package com.tellenn.artifacts.realtime

import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.event.ActiveEvent
import com.tellenn.artifacts.api.model.log.GameLog
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.slf4j.LoggerFactory

/** The upstream websocket envelope: every server message is `{type, data}`. */
@Serializable
data class WsEnvelope(
	val type: String,
	val data: JsonElement,
)

/** A decoded, persistable notification. [payload] is always JSON text. */
sealed interface RealtimeMessage {
	val type: String
	val payload: String
}

data class WorldEventMessage(
	override val type: String,
	val event: ActiveEvent,
	override val payload: String,
) : RealtimeMessage

data class AccountLogMessage(
	override val type: String,
	val log: GameLog,
	override val payload: String,
) : RealtimeMessage

/** Announcement/version payloads have no upstream schema to decode into. */
data class RawRealtimeMessage(
	override val type: String,
	override val payload: String,
) : RealtimeMessage

/**
 * Decodes the envelope and then its `data` according to the subscription code.
 * Unknown codes are logged and dropped; malformed known payloads remain receive
 * failures so the listener reconnects and reconciles from the HTTP snapshot.
 */
class RealtimeMessageDecoder(
	private val json: Json = GameApiHttp.DEFAULT_JSON,
) {
	fun decode(text: String): RealtimeMessage? {
		val envelope = json.decodeFromString(WsEnvelope.serializer(), text)
		return when (envelope.type) {
			"event_spawn", "event_removed" -> {
				val event = json.decodeFromJsonElement(ActiveEvent.serializer(), envelope.data)
				WorldEventMessage(
					type = envelope.type,
					event = event,
					payload = json.encodeToString(ActiveEvent.serializer(), event),
				)
			}

			"account_log" -> {
				val log = json.decodeFromJsonElement(GameLog.serializer(), envelope.data)
				AccountLogMessage(
					type = envelope.type,
					log = log,
					payload = json.encodeToString(GameLog.serializer(), log),
				)
			}

			"announcement", "version" -> RawRealtimeMessage(
				type = envelope.type,
				payload = envelope.data.toString(),
			)

			else -> {
				log.warn("Dropping unknown realtime message type '{}'.", envelope.type)
				null
			}
		}
	}

	companion object {
		private val log = LoggerFactory.getLogger(RealtimeMessageDecoder::class.java)
	}
}
