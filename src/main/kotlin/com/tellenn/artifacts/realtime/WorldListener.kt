package com.tellenn.artifacts.realtime

import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.model.event.ActiveEvent
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import com.tellenn.artifacts.world.WorldGraphProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The one `GET /events/active` reconciliation read performed after each connect. */
fun interface ActiveEventSource {
	suspend fun active(): DataPage<ActiveEvent>
}

/**
 * Report-only world listener: one supervised coroutine owns the websocket,
 * persists every decoded notification, and maintains the derived active view.
 * Transport and backoff sleeps are injectable so the lifecycle is testable
 * without sockets or wall-clock waiting.
 */
class WorldListener(
	private val config: RealtimeConfig,
	private val gameApiConfig: GameApiConfig,
	private val activeEventSource: ActiveEventSource,
	private val transport: RealtimeTransport,
	private val store: WorldEventStore,
	private val activeEvents: ActiveEventState,
	private val snapshots: CharacterSnapshotStore,
	private val world: WorldGraphProvider,
	private val scope: CoroutineScope = defaultScope(),
	private val initialBackoff: Duration = 5.seconds,
	private val maxBackoff: Duration = 5.minutes,
	private val sleep: suspend (Duration) -> Unit = { delay(it) },
	private val metrics: ArtifactsClientMetrics = ArtifactsClientMetrics.NONE,
) : AutoCloseable {

	private val decoder = RealtimeMessageDecoder()
	private val log = LoggerFactory.getLogger(WorldListener::class.java)

	@Volatile
	private var job: Job? = null

	/** True while the listener coroutine is live (the gauge in `EngineMetrics` reads it). */
	val isRunning: Boolean
		get() = job?.isActive == true

	/** Starts best-effort. A missing token or disabled listener is a safe no-op. */
	@Synchronized
	fun start() {
		if (!config.enabled) {
			log.info("Realtime world listener is disabled.")
			return
		}
		if (gameApiConfig.token.isBlank()) {
			log.warn("Realtime world listener not started: ARTIFACTS_API_TOKEN is missing.")
			return
		}
		if (job?.isActive == true) return
		job = scope.launch(CoroutineName("world-listener")) { listenForever() }
		log.info("Realtime world listener started.")
	}

	/** Connects, authenticates, reconciles, then consumes until failure or cancellation. */
	internal suspend fun listenForever() {
		var retryDelay = initialBackoff.coerceAtMost(maxBackoff)
		while (currentCoroutineContext().isActive) {
			try {
				val session = transport.connect()
				try {
					session.authenticate(gameApiConfig.token, config.subscriptions)
					reconcile()
					// A fully established connection starts a fresh backoff streak.
					retryDelay = initialBackoff.coerceAtMost(maxBackoff)
					receiveLoop(session)
				} finally {
					session.close()
				}
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				metrics.worldReconnect()
				val wait = retryDelay
				retryDelay = (retryDelay * 2).coerceAtMost(maxBackoff)
				log.warn(
					"Realtime world listener disconnected: {} — reconnecting in {}.",
					failure.message,
					wait,
				)
				sleep(wait)
			}
		}
	}

	private suspend fun reconcile() {
		val active = activeEventSource.active()
		activeEvents.replaceAll(active.data)
		applyMapChanges(active.data.map { it.map })
		log.info("Reconciled {} active world event(s).", active.data.size)
	}

	internal suspend fun receiveLoop(session: RealtimeSession) {
		while (true) {
			val text = session.receive() ?: throw IOException("Realtime websocket closed")
			val message = decoder.decode(text)
			if (message == null) {
				metrics.worldEvent("undecoded")
				continue
			}
			metrics.worldEvent(message.type)
			store.append(message.type, message.payload)
			when (message) {
				is WorldEventMessage -> when (message.type) {
					"event_spawn" -> {
						activeEvents.spawn(message.event)
						applyMapChanges(listOf(message.event.map))
					}

					"event_removed" -> {
						activeEvents.remove(message.event)
						applyMapChanges(listOf(message.event.previousMap))
					}
				}

				is AccountLogMessage -> snapshots.update(message.log)

				is RawRealtimeMessage -> Unit
			}
		}
	}

	/** Keeps the world graph current with event map changes; never takes the listener down. */
	private suspend fun applyMapChanges(maps: Collection<GameMap>) {
		try {
			world.upsertAll(maps)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (failure: Exception) {
			log.warn("Could not apply {} event map change(s) to the world graph: {}", maps.size, failure.message)
		}
	}

	override fun close() {
		job?.cancel()
		scope.cancel(CancellationException("World listener stopped"))
	}

	companion object {
		private val log = LoggerFactory.getLogger(WorldListener::class.java)

		private fun defaultScope(): CoroutineScope = CoroutineScope(
			SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { context, throwable ->
				log.error("World listener '{}' failed: {}", context[CoroutineName]?.name, throwable.message, throwable)
			},
		)
	}
}
