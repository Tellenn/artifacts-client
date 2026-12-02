package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.pilot.CharacterRoster
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs

/**
 * The start-of-job routine, shared by every job: before a character starts its
 * role's activity, it goes to the bank and empties itself there — inventory and
 * gold — so every loop begins from a clean, known state.
 *
 * Per character, this runs:
 *  1. fetch the character data (position, inventory, gold);
 *  2. find the nearest bank tile and move there (skipped if already on it;
 *     a cross-layer destination moves by map id);
 *  3. deposit the whole inventory, then all the gold (skipped when empty);
 *  4. fetch the character data again — the returned [Character] is the
 *     updated, post-initialization state.
 */
class JobInitializer(private val gameApi: GameApi) {

	/** Runs [initialize] for every roster character, in parallel. Returns the updated character per name. */
	suspend fun initializeAll(): Map<String, Character> = coroutineScope {
		CharacterRoster.all.map { definition ->
			async { definition.name to initialize(definition.name) }
		}.awaitAll().toMap()
	}

	/** The start-of-job routine for one character; returns its refreshed data. */
	suspend fun initialize(character: String): Character {
		val before = gameApi.docs.characters.get(character)
		val bank = nearestBankTile(before)

		if (before.mapId != bank.mapId || before.x != bank.x || before.y != bank.y) {
			if (bank.layer != before.layer) {
				gameApi.actions.characters.move(character, x = bank.x, y = bank.y, mapId = bank.mapId)
			} else {
				gameApi.actions.characters.move(character, x = bank.x, y = bank.y)
			}
		}

		if (before.inventory.isNotEmpty()) {
			gameApi.actions.bank.depositItem(
				character,
				before.inventory.map { SimpleItem(code = it.code, quantity = it.quantity) },
			)
		}
		if (before.gold > 0) {
			gameApi.actions.bank.depositGold(character, before.gold)
		}

		return gameApi.docs.characters.get(character)
	}

	/** Nearest bank tile to the character, preferring banks on its current layer. */
	private suspend fun nearestBankTile(character: Character): GameMap {
		val banks = allBankTiles()
		if (banks.isEmpty()) error("The world exposes no bank tiles (content_type=bank); cannot initialize.")

		val sameLayer = banks.filter { it.layer == character.layer }
		val candidates = if (sameLayer.isNotEmpty()) sameLayer else banks
		return checkNotNull(
			candidates.minByOrNull { bank -> abs(bank.x - character.x) + abs(bank.y - character.y) },
		)
	}

	/** All bank tiles of the world, following pagination. */
	private suspend fun allBankTiles(): List<GameMap> {
		val size = 100
		val first = gameApi.docs.maps.getAll(contentType = MapContentType.BANK, page = 1, size = size)
		val remaining = (2..first.pages).flatMap { page ->
			gameApi.docs.maps.getAll(contentType = MapContentType.BANK, page = page, size = size).data
		}
		return first.data + remaining
	}
}
