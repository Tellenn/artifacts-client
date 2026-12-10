package com.tellenn.artifacts.realtime

import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.event.ActiveEvent
import com.tellenn.artifacts.api.model.log.GameLog
import com.tellenn.artifacts.api.model.log.LogType
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import com.tellenn.artifacts.support.FakeWorldEventStore
import com.tellenn.artifacts.support.FakeWorldGraph
import com.tellenn.artifacts.world.WorldGraph
import com.tellenn.artifacts.support.sampleActiveEvent
import com.tellenn.artifacts.support.sampleCharacter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class WorldListenerTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private class FakeSession : RealtimeSession {
		val messages = Channel<String>(Channel.UNLIMITED)
		val authentications = mutableListOf<Pair<String, List<String>>>()
		var closed = false

		override suspend fun authenticate(token: String, subscriptions: List<String>) {
			authentications += token to subscriptions.toList()
		}

		override suspend fun receive(): String? = messages.receive()

		override suspend fun close() {
			closed = true
			messages.close()
		}
	}

	private class FakeTransport(private val factory: () -> RealtimeSession) : RealtimeTransport {
		val sessions = mutableListOf<RealtimeSession>()
		override suspend fun connect(): RealtimeSession = factory().also { sessions += it }
		override fun close() = Unit
	}

	private fun activeSource(active: List<ActiveEvent>, calls: MutableList<Int>) = ActiveEventSource {
		calls += 1
		DataPage(active, active.size, 1, active.size.coerceAtLeast(1), 1)
	}

	private fun CoroutineScope.listener(
		config: RealtimeConfig = RealtimeConfig(enabled = true),
		apiConfig: GameApiConfig = GameApiConfig(token = "test-token"),
		activeEventSource: ActiveEventSource,
		transport: RealtimeTransport,
		store: WorldEventStore = FakeWorldEventStore(),
		activeEvents: ActiveEventState = ActiveEventState(),
		snapshots: CharacterSnapshotStore = CharacterSnapshotStore(),
		world: FakeWorldGraph = FakeWorldGraph(WorldGraph(emptyList(), emptyMap())),
		initialBackoff: Duration = 5.seconds,
		maxBackoff: Duration = 5.minutes,
		sleep: suspend (Duration) -> Unit = { kotlinx.coroutines.delay(it) },
		metrics: ArtifactsClientMetrics = ArtifactsClientMetrics.NONE,
	) = WorldListener(
		config,
		apiConfig,
		activeEventSource,
		transport,
		store,
		activeEvents,
		snapshots,
		world,
		this,
		initialBackoff,
		maxBackoff,
		sleep,
		metrics,
	)

	private fun eventEnvelope(type: String, event: ActiveEvent): String =
		"""{"type":"$type","data":${json.encodeToString(ActiveEvent.serializer(), event)}}"""

	@Test
	fun `the listener refuses to start without a token`() = runTest {
		val transport = FakeTransport { error("must not connect") }
		val calls = mutableListOf<Int>()
		val listener = backgroundScope.listener(
			apiConfig = GameApiConfig(token = ""),
			activeEventSource = activeSource(emptyList(), calls),
			transport = transport,
		)
		try {
			listener.start()
			runCurrent()
			assertTrue(transport.sessions.isEmpty())
			assertTrue(calls.isEmpty())
		} finally {
			listener.close()
		}
	}

	@Test
	fun `start launches the listener when enabled and authenticated`() = runTest {
		val session = FakeSession()
		val calls = mutableListOf<Int>()
		val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
		val listener = scope.listener(
			activeEventSource = activeSource(emptyList(), calls),
			transport = FakeTransport { session },
		)
		try {
			listener.start()

			assertEquals(1, session.authentications.size)
			assertEquals(1, calls.size)
		} finally {
			listener.close()
		}
	}

	@Test
	fun `the receive loop persists decoded messages and applies event deltas`() = runTest {
		val initial = sampleActiveEvent(code = "initial", mapId = 1)
		val spawned = sampleActiveEvent(code = "goblin", mapId = 7, x = 4, y = 5)
		val session = FakeSession()
		val transport = FakeTransport { session }
		val calls = mutableListOf<Int>()
		val store = FakeWorldEventStore()
		val activeEvents = ActiveEventState().apply { spawn(sampleActiveEvent(code = "stale")) }
		val registry = SimpleMeterRegistry()
		val world = FakeWorldGraph(WorldGraph(emptyList(), emptyMap()))
		val listener = backgroundScope.listener(
			activeEventSource = activeSource(listOf(initial), calls),
			transport = transport,
			store = store,
			activeEvents = activeEvents,
			world = world,
			metrics = ArtifactsClientMetrics(registry),
		)
		val job = launch { listener.listenForever() }
		try {
			advanceUntilIdle()

			assertEquals(listOf("test-token" to RealtimeConfig.DEFAULT_SUBSCRIPTIONS), session.authentications)
			assertEquals(listOf(initial), activeEvents.snapshot(), "reconciliation replaces stale state")

			session.messages.send(eventEnvelope("event_spawn", spawned))
			session.messages.send("""{"type":"account_log","data":{"character":"Gustave","account":"tellenn","type":"gathering","description":"Mined copper","content":{},"cooldown":2,"created_at":"2026-12-01T00:00:00Z"}}""")
			session.messages.send("""{"type":"announcement","data":{"message":"maintenance"}}""")
			session.messages.send("""{"type":"raid_started","data":{"unknown":true}}""")
			session.messages.send(eventEnvelope("event_removed", spawned))
			runCurrent()

			assertEquals(
				listOf("event_spawn", "account_log", "announcement", "event_removed"),
				store.all().map { it.type },
				"the unknown upstream code is logged and never persisted",
			)
			assertEquals(listOf(initial), activeEvents.snapshot(), "the remove delta removes only its event")
			assertEquals(
				listOf(1, 7, 7),
				world.upserted.map { it.mapId },
				"connect reconciles the active event maps, spawn applies the event map, remove restores the previous one",
			)
			assertEquals(1.0, registry.get("artifacts.client.world.events").tag("type", "event_spawn").counter().count())
			assertEquals(1.0, registry.get("artifacts.client.world.events").tag("type", "account_log").counter().count())
			assertEquals(1.0, registry.get("artifacts.client.world.events").tag("type", "undecoded").counter().count())
		} finally {
			job.cancel()
			listener.close()
			runCurrent()
		}
	}

	@Test
	fun `an account log feeds the character snapshot store`() = runTest {
		val session = FakeSession()
		val snapshots = CharacterSnapshotStore()
		val listener = backgroundScope.listener(
			activeEventSource = activeSource(emptyList(), mutableListOf()),
			transport = FakeTransport { session },
			snapshots = snapshots,
		)
		val job = launch { listener.listenForever() }
		try {
			advanceUntilIdle()

			val character = sampleCharacter("Kepo", x = 4, y = 2, gold = 12)
			val log = GameLog(
				character = character.name,
				account = "tellenn",
				type = LogType.MOVEMENT,
				description = "Moved",
				content = buildJsonObject {
					put("character", json.encodeToJsonElement(Character.serializer(), character))
				},
				cooldown = 5,
				createdAt = "2026-12-01T00:00:00Z",
			)
			session.messages.send("""{"type":"account_log","data":${json.encodeToString(GameLog.serializer(), log)}}""")
			runCurrent()

			assertEquals(character, snapshots.get("Kepo"))
		} finally {
			job.cancel()
			listener.close()
			runCurrent()
		}
	}

	@Test
	fun `a connection drop reconnects after the initial virtual backoff and reconciles again`() = runTest {
		val first = FakeSession()
		val second = FakeSession()
		var connections = 0
		val transport = FakeTransport {
			connections += 1
			if (connections == 1) first else second
		}
		val calls = mutableListOf<Int>()
		val registry = SimpleMeterRegistry()
		val listener = backgroundScope.listener(
			activeEventSource = activeSource(emptyList(), calls),
			transport = transport,
			metrics = ArtifactsClientMetrics(registry),
		)
		val job = launch { listener.listenForever() }
		try {
			advanceUntilIdle()
			assertEquals(1, connections)
			assertEquals(1, calls.size)

			first.messages.close()
			runCurrent()
			assertEquals(1.0, registry.get("artifacts.client.world.reconnects").counter().count())
			advanceTimeBy(4_999)
			runCurrent()
			assertEquals(1, connections, "the five-second backoff has not elapsed")

			advanceTimeBy(1)
			runCurrent()
			assertEquals(2, connections)
			assertEquals(2, calls.size, "every reconnect performs a fresh active-events refetch")
			assertEquals(1, second.authentications.size)
		} finally {
			job.cancel()
			listener.close()
			runCurrent()
		}
	}

	@Test
	fun `consecutive connection failures use capped exponential backoff`() = runTest {
		val waits = mutableListOf<Duration>()
		val transport = FakeTransport { throw IOException("offline") }
		val listener = backgroundScope.listener(
			activeEventSource = activeSource(emptyList(), mutableListOf()),
			transport = transport,
			sleep = {
				waits += it
				if (waits.size == 7) throw CancellationException("stop test")
			},
		)

		assertFailsWith<CancellationException> { listener.listenForever() }
		assertEquals(
			listOf(5.seconds, 10.seconds, 20.seconds, 40.seconds, 80.seconds, 160.seconds, 300.seconds),
			waits,
		)
	}
}
