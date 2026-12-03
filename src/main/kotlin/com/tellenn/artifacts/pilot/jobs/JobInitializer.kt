package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MovementService
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.springframework.stereotype.Service

/**
 * The start-of-job routine, shared by every job: before a character starts its
 * role's activity, it goes to the bank and empties itself there — inventory and
 * gold — so every loop begins from a clean, known state.
 *
 * Per character, this runs:
 *  1. fetch the character data (position, inventory, gold);
 *  2. move to the nearest bank tile via [MovementService] (skipped when
 *     already parked on it);
 *  3. deposit the whole inventory, then all the gold via [BankService]
 *     (each skipped when empty) — the returned [Character] is the updated,
 *     post-initialization state straight from the action responses.
 */
@Service
class JobInitializer(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
) {

	/** Runs [initialize] for every roster character, in parallel. Returns the updated character per name. */
	suspend fun initializeAll(): Map<String, Character> = coroutineScope {
		CharacterRoster.all.map { definition ->
			async { definition.name to initialize(definition.name) }
		}.awaitAll().toMap()
	}

	/** The start-of-job routine for one character; returns its refreshed data. */
	suspend fun initialize(character: String): Character {
		val before = gameApi.docs.characters.get(character)
		val parked = movement.moveToNearest(before, MapContentType.BANK)
		return bank.depositAll(parked)
	}
}
