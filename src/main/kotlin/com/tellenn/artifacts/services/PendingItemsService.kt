package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.account.PendingItem
import com.tellenn.artifacts.api.model.character.Character
import org.springframework.stereotype.Service

/**
 * The account's pending deliveries (raid rewards land there, roadmap #9):
 * the account-wide queue of items and gold the game owes us, and the claim
 * action that moves one delivery onto a character.
 *
 * Low-level: it calls the documentation read and the claim action directly;
 * banking what was claimed is the caller's business ([BankService]).
 */
@Service
class PendingItemsService(
	private val gameApi: GameApi,
) {

	/** Every pending delivery, following pagination. A free account-wide read. */
	suspend fun pending(): List<PendingItem> {
		val size = 100
		val all = mutableListOf<PendingItem>()
		var page = 1
		while (true) {
			val result = gameApi.docs.account.pendingItems(page = page, size = size)
			all += result.data
			if (page >= result.pages) return all
			page += 1
		}
	}

	/** Claim delivery [id] with [character]; returns the post-claim character. */
	suspend fun claim(character: Character, id: String): Character =
		gameApi.actions.give.claimItem(character.name, id).character
}
