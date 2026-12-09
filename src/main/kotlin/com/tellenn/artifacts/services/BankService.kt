package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.SimpleItem
import org.springframework.stereotype.Service

/**
 * Bank operations — **at-bank only**: every call assumes the character stands
 * on a bank tile. Getting there is the caller's business ([MovementService]);
 * this service never moves anyone.
 *
 * Low-level: it calls the bank action API directly and returns the
 * post-action character data embedded in the responses. [contents] is the
 * one exception on movement: a free account-wide read, no bank tile needed.
 */
@Service
class BankService(
	private val gameApi: GameApi,
) {

	/**
	 * Everything currently in the account bank, as item code → total
	 * quantity, following pagination. A free read (no cooldown, no tile).
	 */
	suspend fun contents(): Map<String, Int> {
		val size = 100
		var page = 1
		val stock = mutableMapOf<String, Int>()
		while (true) {
			val result = gameApi.docs.account.bankItems(page = page, size = size)
			result.data.forEach { stock.merge(it.code, it.quantity, Int::plus) }
			if (page >= result.pages) return stock
			page += 1
		}
	}

	/**
	 * Deposit the whole inventory, then all the gold; each step is skipped
	 * when there is nothing to deposit. [depositGold] false keeps the gold on
	 * the character (a gather trip only needs the bag emptied, and carried
	 * gold may be what a bank's access condition asks for). [keep] is a set of
	 * item codes left in the bag (travel potions the character should not lose
	 * at every bank trip). Returns the post-deposit character — the snapshot
	 * as given when nothing was deposited.
	 */
	suspend fun depositAll(character: Character, depositGold: Boolean = true, keep: Set<String> = emptySet()): Character {
		var current = character
		val carried = character.inventory.filter { it.isOccupied && it.code !in keep }
		if (carried.isNotEmpty()) {
			current = gameApi.actions.bank.depositItem(
				character.name,
				carried.map { SimpleItem(code = it.code, quantity = it.quantity) },
			).character
		}
		if (depositGold && character.gold > 0) {
			current = gameApi.actions.bank.depositGold(character.name, character.gold).character
		}
		return current
	}

	/** Take [items] from the bank into the character's inventory. Returns the post-withdraw character. */
	suspend fun withdraw(character: Character, items: List<SimpleItem>): Character =
		gameApi.actions.bank.withdrawItem(character.name, items).character

	/** Withdraw [quantity] gold from the bank. Returns the post-withdraw character. */
	suspend fun withdrawGold(character: Character, quantity: Int): Character =
		gameApi.actions.bank.withdrawGold(character.name, quantity).character
}
