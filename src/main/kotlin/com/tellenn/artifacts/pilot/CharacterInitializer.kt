package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.AddCharacter
import com.tellenn.artifacts.crew.CharacterDefinition
import com.tellenn.artifacts.crew.CharacterRoster
import org.springframework.stereotype.Service

/**
 * Makes the account match [CharacterRoster]: lists our characters and creates
 * any roster entry that does not exist yet (name + skin), via
 * `POST /characters/create`.
 *
 * Meant to run as part of the start-up routine (roadmap #1): call
 * [ensureRoster] once at boot, before starting any character loop. It does NOT
 * delete characters that are not in the roster, and it is idempotent — safe to
 * re-run.
 */
@Service
class CharacterInitializer(private val gameApi: GameApi) {

	/** Outcome of one initialization pass. */
	data class RosterState(
		/** Roster names that already existed on the account. */
		val present: List<String>,
		/** Roster entries created by this pass. */
		val created: List<CharacterDefinition>,
	) {
		val complete: Boolean get() = created.isEmpty()
	}

	suspend fun ensureRoster(): RosterState {
		val existing = gameApi.docs.account.myCharacters().map { it.name }.toSet()
		val missing = CharacterRoster.all.filter { it.name !in existing }

		missing.forEach { definition ->
			gameApi.docs.characters.create(AddCharacter(name = definition.name, skin = definition.skin))
		}

		return RosterState(
			present = CharacterRoster.all.map { it.name }.filter { it in existing },
			created = missing,
		)
	}
}
