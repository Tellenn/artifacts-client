package com.tellenn.artifacts.realtime

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.url
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException

/** Small injectable boundary around the production websocket session. */
interface RealtimeTransport : AutoCloseable {
	suspend fun connect(): RealtimeSession
}

/** One websocket connection. [authenticate] must be its first outbound message. */
interface RealtimeSession {
	suspend fun authenticate(token: String, subscriptions: List<String>)
	suspend fun receive(): String?
	suspend fun close()
}

/** Production CIO websocket transport. No socket is opened until [connect]. */
class KtorRealtimeTransport(
	baseUrl: String,
	private val client: HttpClient = HttpClient(CIO) {
		install(WebSockets)
	},
) : RealtimeTransport {

	private val baseUrl = baseUrl.trimEnd('/')

	override suspend fun connect(): RealtimeSession =
		KtorRealtimeSession(client.webSocketSession { url(this@KtorRealtimeTransport.baseUrl) })

	override fun close() = client.close()

	private class KtorRealtimeSession(
		private val session: DefaultClientWebSocketSession,
	) : RealtimeSession {

		override suspend fun authenticate(token: String, subscriptions: List<String>) {
			val auth = buildJsonObject {
				put("token", token)
				putJsonArray("subscriptions") {
					subscriptions.forEach { add(JsonPrimitive(it)) }
				}
			}
			session.send(Frame.Text(auth.toString()))
		}

		override suspend fun receive(): String? {
			while (true) {
				return when (val frame = session.incoming.receive()) {
					is Frame.Text -> frame.readText()
					is Frame.Binary -> throw IOException("Realtime websocket returned a binary frame")
					is Frame.Close -> null
					else -> continue
				}
			}
		}

		override suspend fun close() {
			session.close(CloseReason(CloseReason.Codes.NORMAL, "Realtime session closed"))
		}
	}
}
