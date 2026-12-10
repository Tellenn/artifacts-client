package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.realtime.CharacterSnapshotStore
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReportStreamServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	/** Records what the stream sends it; [alive] false simulates a gone client. */
	private class FakeSubscriber : StreamSubscriber {
		val sent = mutableListOf<Character>()
		var alive = true
		var pings = 0
		var completed = false

		override fun send(character: Character): Boolean {
			if (!alive) return false
			sent += character
			return true
		}

		override fun keepAlive(): Boolean {
			if (!alive) return false
			pings += 1
			return true
		}

		override fun complete() {
			completed = true
		}
	}

	/** A scripted [GameApi] serving one character per roster member, recording each read. */
	private fun gameApi(characters: Map<String, Character>, reads: MutableList<String>): GameApi {
		val engine = MockEngine { request ->
			val name = request.url.encodedPath.trimStart('/').removePrefix("characters/")
			reads += name
			respond(
				json.encodeToString(
					GameEnvelope.serializer(Character.serializer()),
					GameEnvelope(characters[name] ?: error("unexpected character: $name")),
				),
			)
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	private val crew: Map<String, Character> = CharacterRoster.all.associate { definition ->
		definition.name to sampleCharacter(definition.name, x = definition.role.ordinal)
	}

	private fun seededStore() = CharacterSnapshotStore(json).apply {
		crew.values.forEach { put(it) }
	}

	@Test
	fun `register sends every crew member's snapshot and reads only the unknown ones`() = runTest {
		val store = CharacterSnapshotStore(json)
		store.put(crew.getValue("Kepo"))
		val reads = mutableListOf<String>()
		val subscriber = FakeSubscriber()

		ReportStreamService(store, gameApi(crew, reads)).register(subscriber)

		assertEquals(CharacterRoster.all.map { it.name }.toSet(), subscriber.sent.map { it.name }.toSet())
		assertEquals(4, reads.size, "Kepo came from the store")
		assertFalse(reads.contains("Kepo"))
		assertEquals(crew.getValue("Cloud"), store.get("Cloud"), "a fresh read seeds the store")
	}

	@Test
	fun `a new snapshot is pushed to every subscriber as a complete replacement`() = runTest {
		val store = seededStore()
		val service = ReportStreamService(store, gameApi(emptyMap(), mutableListOf()))
		val first = FakeSubscriber()
		val second = FakeSubscriber()
		service.register(first)
		service.register(second)
		first.sent.clear()
		second.sent.clear()

		val updated = crew.getValue("Kepo").copy(x = 9, y = 1, gold = 123)
		store.put(updated)

		assertEquals(listOf(updated), first.sent, "the whole state is sent, not a patch")
		assertEquals(listOf(updated), second.sent, "every subscriber gets it")
		assertEquals(9, first.sent.single().x)
		assertEquals(123, first.sent.single().gold)
	}

	@Test
	fun `a dead subscriber is dropped on the next push and completed`() = runTest {
		val store = seededStore()
		val service = ReportStreamService(store, gameApi(emptyMap(), mutableListOf()))
		val live = FakeSubscriber()
		val dead = FakeSubscriber()
		service.register(live)
		service.register(dead)
		live.sent.clear()
		dead.sent.clear()

		dead.alive = false
		store.put(sampleCharacter("Kepo", x = 5))

		assertEquals(1, live.sent.size)
		assertTrue(dead.completed)
		service.heartbeat()
		assertEquals(1, live.pings, "a dropped subscriber is never pinged again")
		assertEquals(0, dead.pings)
	}

	@Test
	fun `a subscriber that cannot take the initial snapshot is dropped`() = runTest {
		val subscriber = FakeSubscriber().apply { alive = false }

		ReportStreamService(CharacterSnapshotStore(json), gameApi(crew, mutableListOf())).register(subscriber)

		assertTrue(subscriber.completed)
		assertTrue(subscriber.sent.isEmpty())
	}

	@Test
	fun `the payload keeps defaults and nulls so the front sees the full character shape`() {
		val encoded = ReportStreamService.STREAM_JSON.encodeToString(
			Character.serializer(),
			sampleCharacter("Kepo", inventory = listOf(InventorySlot(slot = 0, code = "copper", quantity = 3))),
		)
		val payload = json.parseToJsonElement(encoded).jsonObject

		assertEquals(JsonPrimitive(100), payload["max_hp"])
		assertEquals(1, payload["inventory"]!!.jsonArray.size)
		assertEquals(0, payload["effects"]!!.jsonArray.size, "an empty default list is still sent")
		assertEquals(JsonNull, payload["cooldown_expiration"], "an explicit null is still sent")
		assertEquals(JsonPrimitive("overworld"), payload["layer"])
	}

	/** Captures the assembled SSE wire instead of writing it to a response. */
	private class CapturingEmitter : SseEmitter(0L) {
		val events = mutableListOf<String>()

		override fun send(builder: SseEventBuilder) {
			events += builder.build().joinToString("") { it.data as String }
		}

		override fun complete() = Unit
	}

	@Test
	fun `the SSE wire names the character event and carries the full JSON`() {
		val emitter = CapturingEmitter()
		val subscriber = SseSubscriber(emitter, ReportStreamService.STREAM_JSON)
		val character = sampleCharacter("Kepo", x = 2, gold = 9)

		assertTrue(subscriber.send(character))
		val wire = emitter.events.single()
		assertTrue(wire.contains("event:${ReportStreamService.CHARACTER_EVENT}"), wire)
		val data = wire.substringAfter("data: ").trim()
		assertEquals(character, json.decodeFromString(Character.serializer(), data), "the payload round-trips whole")

		assertTrue(subscriber.keepAlive())
		assertTrue(emitter.events.last().startsWith(":"), "a heartbeat is an SSE comment")
	}
}
