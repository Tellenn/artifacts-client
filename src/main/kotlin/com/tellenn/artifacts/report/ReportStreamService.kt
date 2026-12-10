package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.realtime.CharacterSnapshotStore
import jakarta.annotation.PreDestroy
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * One live subscriber of the report stream: the seam the SSE emitter sits
 * behind, so the push policy is testable without an HTTP response.
 */
interface StreamSubscriber {
	/** Sends one full character snapshot; false when the client is gone. */
	fun send(character: Character): Boolean

	/** Sends a heartbeat so an idle stream is not closed by a proxy; false when the client is gone. */
	fun keepAlive(): Boolean

	fun complete()
}

/**
 * The front-end push channel (roadmap #18): every subscriber receives one
 * `character` event per full snapshot, never a delta.
 *
 * The stream is fed by the [CharacterSnapshotStore] the world listener fills
 * from the game websocket, so it adds no game reads of its own; only a member
 * never seen before is read once when a subscriber arrives. One shared
 * heartbeat keeps idle connections alive and drops the dead ones.
 */
@Service
class ReportStreamService(
	private val snapshots: CharacterSnapshotStore,
	private val gameApi: GameApi,
) : AutoCloseable {

	// Kept out of the constructor: Spring 7 resolves Kotlin constructors with
	// defaulted parameters through the synthetic one (a DefaultConstructorMarker
	// dependency), so only real dependencies may be constructor parameters.
	private val json: Json = STREAM_JSON
	private val heartbeatInterval: Duration = HEARTBEAT_INTERVAL

	private val subscribers = CopyOnWriteArrayList<StreamSubscriber>()
	private val observation = snapshots.observe { character -> publish(character) }

	@Volatile
	private var scheduler: ScheduledExecutorService? = null

	/**
	 * Registers [subscriber] and sends it every crew member's current snapshot,
	 * reading a member from the game only when the store has never seen it.
	 */
	suspend fun register(subscriber: StreamSubscriber) {
		subscribers += subscriber
		for (definition in CharacterRoster.all) {
			val character = snapshots.get(definition.name) ?: read(definition.name) ?: continue
			if (!subscriber.send(character)) {
				drop(subscriber)
				return
			}
		}
	}

	/** The HTTP entry point: one SSE emitter wired to the stream. */
	suspend fun subscribe(): SseEmitter {
		val emitter = SseEmitter(0L)
		val subscriber = SseSubscriber(emitter, json)
		emitter.onCompletion { subscribers -= subscriber }
		emitter.onError { subscribers -= subscriber }
		emitter.onTimeout {
			subscribers -= subscriber
			emitter.complete()
		}
		runCatching { emitter.send(SseEmitter.event().reconnectTime(RECONNECT_TIME_MS)) }
		register(subscriber)
		startHeartbeat()
		return emitter
	}

	/** Pushes one full snapshot to every subscriber, dropping the dead ones. */
	fun publish(character: Character) {
		for (subscriber in subscribers.toList()) {
			if (!subscriber.send(character)) drop(subscriber)
		}
	}

	/** One heartbeat round: pings every subscriber, dropping the dead ones. */
	internal fun heartbeat() {
		for (subscriber in subscribers.toList()) {
			if (!subscriber.keepAlive()) drop(subscriber)
		}
	}

	private fun drop(subscriber: StreamSubscriber) {
		subscribers -= subscriber
		subscriber.complete()
	}

	private suspend fun read(name: String): Character? = try {
		gameApi.docs.characters.get(name).also { snapshots.put(it) }
	} catch (cancelled: CancellationException) {
		throw cancelled
	} catch (failure: Exception) {
		log.warn(
			"Initial stream snapshot for {} failed: {} — the next account log will carry it.",
			name,
			failure.message,
		)
		null
	}

	private fun startHeartbeat() {
		if (scheduler != null) return
		synchronized(this) {
			if (scheduler != null) return
			val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
				Thread(runnable, "report-stream-heartbeat").apply { isDaemon = true }
			}
			executor.scheduleAtFixedRate(
				{ heartbeat() },
				heartbeatInterval.inWholeMilliseconds,
				heartbeatInterval.inWholeMilliseconds,
				TimeUnit.MILLISECONDS,
			)
			scheduler = executor
		}
	}

	@PreDestroy
	override fun close() {
		observation.close()
		scheduler?.shutdownNow()
		scheduler = null
		for (subscriber in subscribers.toList()) drop(subscriber)
	}

	companion object {
		private val log = LoggerFactory.getLogger(ReportStreamService::class.java)

		/** The event name of one character snapshot. */
		const val CHARACTER_EVENT = "character"

		/** The `retry:` hint handed to `EventSource` (it reconnects by itself). */
		const val RECONNECT_TIME_MS = 3_000L

		val HEARTBEAT_INTERVAL: Duration = 30.seconds

		/**
		 * The SSE payload encoder: unlike [GameApiHttp.DEFAULT_JSON] it keeps
		 * defaults and explicit nulls, so the front receives every field of the
		 * character shape it already knows (empty inventory, null task, …).
		 */
		val STREAM_JSON: Json = Json(from = GameApiHttp.DEFAULT_JSON) {
			encodeDefaults = true
			explicitNulls = true
		}
	}
}

/** The SSE wire around one emitter: named events, heartbeats as comments. */
internal class SseSubscriber(
	private val emitter: SseEmitter,
	private val json: Json,
) : StreamSubscriber {

	@Synchronized
	override fun send(character: Character): Boolean = runCatching {
		emitter.send(
			SseEmitter.event()
				.name(ReportStreamService.CHARACTER_EVENT)
				.data(json.encodeToString(Character.serializer(), character)),
		)
	}.isSuccess

	@Synchronized
	override fun keepAlive(): Boolean = runCatching {
		emitter.send(SseEmitter.event().comment("ping"))
	}.isSuccess

	@Synchronized
	override fun complete() {
		runCatching { emitter.complete() }
	}
}
