package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import org.springframework.stereotype.Service

/**
 * Combat actions: fighting the monster hosted on the character's tile, and
 * resting to recover. Low-level: it calls the action API directly and
 * returns the post-action character data; moving to the monster is the
 * caller's business ([MovementService]).
 */
@Service
class CombatService(
	private val gameApi: GameApi,
) {

	/**
	 * Start a fight against the monster on the character's tile. Solo fights
	 * only (v1): returns the fighter's post-fight data, picked from the
	 * response's participants.
	 */
	suspend fun fight(character: Character): Character {
		val result = gameApi.actions.characters.fight(character.name)
		return result.characters.first { it.name == character.name }
	}

	/**
	 * Recover hit points by resting — one call heals to full; the cooldown
	 * the game reports scales with the HP restored.
	 */
	suspend fun rest(character: Character): Character =
		gameApi.actions.characters.rest(character.name).character
}
