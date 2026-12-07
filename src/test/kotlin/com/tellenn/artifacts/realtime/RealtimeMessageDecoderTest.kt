package com.tellenn.artifacts.realtime

import com.tellenn.artifacts.api.model.log.LogType
import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertFailsWith

class RealtimeMessageDecoderTest {

	private val decoder = RealtimeMessageDecoder()

	private fun eventJson(code: String = "goblin", mapId: Int = 7): String {
		val map = """{"map_id":$mapId,"name":"Map","skin":"grass","x":4,"y":5,"layer":"overworld","access":{"type":"standard"}}"""
		return """{"name":"Goblin","code":"$code","map":$map,"previous_map":$map,"duration":300,"expiration":"2026-12-01T00:05:00Z","created_at":"2026-12-01T00:00:00Z"}"""
	}

	@Test
	fun `event spawn and removed decode ActiveEvent data`() {
		for (type in listOf("event_spawn", "event_removed")) {
			val message = assertIs<WorldEventMessage>(decoder.decode("""{"type":"$type","data":${eventJson()}}"""))

			assertEquals(type, message.type)
			assertEquals("goblin", message.event.code)
			assertEquals(7, message.event.map.mapId)
			assertEquals(4, message.event.map.x)
			assertEquals(5, message.event.map.y)
			assertEquals(eventJson(), message.payload)
		}
	}

	@Test
	fun `account log decodes the GameLog schema`() {
		val payload = """{"character":"Gustave","account":"tellenn","type":"gathering","description":"Mined copper","content":{"code":"copper","quantity":3},"cooldown":2,"cooldown_expiration":"2026-12-01T00:00:02Z","created_at":"2026-12-01T00:00:00Z"}"""

		val message = assertIs<AccountLogMessage>(decoder.decode("""{"type":"account_log","data":$payload}"""))

		assertEquals(LogType.GATHERING, message.log.type)
		assertEquals("Gustave", message.log.character)
		assertEquals(payload, message.payload)
	}

	@Test
	fun `announcement and version retain raw JSON data`() {
		val announcement = assertIs<RawRealtimeMessage>(
			decoder.decode("""{"type":"announcement","data":{"message":"maintenance","minutes":5}}"""),
		)
		val version = assertIs<RawRealtimeMessage>(
			decoder.decode("""{"type":"version","data":{"version":"9.0.0"}}"""),
		)

		assertEquals("announcement", announcement.type)
		assertEquals("""{"message":"maintenance","minutes":5}""", announcement.payload)
		assertEquals("version", version.type)
		assertEquals("""{"version":"9.0.0"}""", version.payload)
	}

	@Test
	fun `unknown message types decode as a drop rather than throwing`() {
		assertNull(decoder.decode("""{"type":"raid_started","data":{"raid":"anything"}}"""))
	}

	@Test
	fun `a malformed known payload remains a receive failure`() {
		assertFailsWith<SerializationException> {
			decoder.decode("""{"type":"event_spawn","data":{"code":"incomplete"}}""")
		}
	}
}
