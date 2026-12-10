package com.tellenn.artifacts.realtime

import com.tellenn.artifacts.api.CharacterSnapshots
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.log.GameLog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The crew's last known full character snapshots (roadmap #18): one [Character]
 * per member, fed by the world listener's `account_log` notifications and read
 * by the front-end push stream.
 *
 * Snapshots are whole states, never deltas: a consumer always replaces what it
 * holds, so a missed update can never leave it inconsistent.
 */
@Service
class CharacterSnapshotStore(private val json: Json = GameApiHttp.DEFAULT_JSON) : CharacterSnapshots {

	private val snapshots = ConcurrentHashMap<String, Character>()
	private val observers = CopyOnWriteArrayList<(Character) -> Unit>()

	/** The last snapshot of [name], or null before anything was seen. */
	override fun get(name: String): Character? = snapshots[name]

	/** Every known snapshot, by character name. */
	fun all(): Map<String, Character> = snapshots.toMap()

	/** Replaces [character]'s snapshot and hands the full new state to every observer. */
	override fun put(character: Character) {
		snapshots[character.name] = character
		observers.forEach { observer -> observer(character) }
	}

	/**
	 * Extracts the full character embedded in an [entry]'s `content.character`
	 * and stores it. A payload that does not decode is logged and skipped: one
	 * odd upstream log never takes the listener (or the stream) down.
	 */
	fun update(entry: GameLog) {
		val element = entry.content["character"] ?: return
		store(element, "account log for ${entry.character}")
	}

	/**
	 * Keeps snapshots fresh from a successful action response: `data.character`
	 * for most actions, `data.characters` for fights (every participant).
	 * Unreadable payloads are logged and skipped, never thrown.
	 */
	override fun onAction(responseText: String) {
		val data = runCatching {
			json.parseToJsonElement(responseText).jsonObject["data"]?.jsonObject
		}.getOrNull() ?: return
		data["character"]?.let { store(it, "action response") }
		data["characters"]?.jsonArray?.forEach { store(it, "action response") }
	}

	private fun store(element: JsonElement, source: String) {
		runCatching { json.decodeFromJsonElement(Character.serializer(), element) }
			.onFailure { log.warn("Skipping {}: unreadable character payload ({})", source, it.message) }
			.getOrNull()?.let(::put)
	}

	/** Observes every stored snapshot; close the handle to stop. */
	fun observe(observer: (Character) -> Unit): AutoCloseable {
		observers += observer
		return AutoCloseable { observers -= observer }
	}

	companion object {
		private val log = LoggerFactory.getLogger(CharacterSnapshotStore::class.java)
	}
}
