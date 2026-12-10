package com.tellenn.artifacts.realtime

import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.log.GameLog
import com.tellenn.artifacts.api.model.log.LogType
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.support.sampleCharacter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CharacterSnapshotStoreTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun accountLog(content: JsonObject) = GameLog(
		character = "Kepo",
		account = "tellenn",
		type = LogType.MOVEMENT,
		description = "Moved",
		content = content,
		cooldown = 5,
		createdAt = "2026-12-01T00:00:00Z",
	)

	private fun characterContent(character: Character) = buildJsonObject {
		put("character", json.encodeToJsonElement(Character.serializer(), character))
	}

	@Test
	fun `an account log stores the embedded full character and notifies observers`() {
		val store = CharacterSnapshotStore(json)
		val observed = mutableListOf<Character>()
		val handle = store.observe { observed += it }
		val character = sampleCharacter(
			"Kepo",
			x = 3,
			y = 4,
			gold = 42,
			inventory = listOf(InventorySlot(slot = 0, code = "copper", quantity = 2)),
		)

		store.update(accountLog(characterContent(character)))

		assertEquals(character, store.get("Kepo"))
		assertEquals(mapOf("Kepo" to character), store.all())
		assertEquals(listOf(character), observed)

		handle.close()
		store.update(accountLog(characterContent(character.copy(gold = 7))))

		assertEquals(7, store.get("Kepo")?.gold, "the latest snapshot replaces the previous one")
		assertEquals(1, observed.size, "a closed observer is not notified")
	}

	@Test
	fun `a log without a character payload is ignored`() {
		val store = CharacterSnapshotStore(json)

		store.update(accountLog(buildJsonObject { put("message", "nothing here") }))

		assertTrue(store.all().isEmpty())
	}

	@Test
	fun `an unreadable character payload is skipped without failing`() {
		val store = CharacterSnapshotStore(json)

		store.update(
			accountLog(
				buildJsonObject {
					put("character", buildJsonObject { put("name", "Kepo") })
				},
			),
		)

		assertTrue(store.all().isEmpty())
	}

	private fun actionResponse(single: Character? = null, participants: List<Character> = emptyList()): String {
		val data = buildJsonObject {
			single?.let { put("character", json.encodeToJsonElement(Character.serializer(), it)) }
			if (participants.isNotEmpty()) {
				put(
					"characters",
					buildJsonArray {
						participants.forEach { add(json.encodeToJsonElement(Character.serializer(), it)) }
					},
				)
			}
		}
		return buildJsonObject { put("data", data) }.toString()
	}

	@Test
	fun `an action response refreshes the character and every fight participant`() {
		val store = CharacterSnapshotStore(json)
		val renoir = sampleCharacter("Renoir", gold = 12)
		val cloud = sampleCharacter("Cloud", gold = 3)

		store.onAction(actionResponse(single = renoir))
		assertEquals(renoir, store.get("Renoir"))

		store.onAction(actionResponse(participants = listOf(cloud, renoir.copy(gold = 99))))
		assertEquals(99, store.get("Renoir")?.gold, "the latest whole state replaces the previous one")
		assertEquals(cloud, store.get("Cloud"))
	}

	@Test
	fun `an unreadable action payload is skipped without failing`() {
		val store = CharacterSnapshotStore(json)

		store.onAction("""{"data":{"character":{"name":"Renoir"}}}""")

		assertTrue(store.all().isEmpty())
	}
}
