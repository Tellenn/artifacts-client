package com.tellenn.artifacts.bank

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.shared.SimpleItem

/**
 * The local bank state boundary: fast reads for every bank consumer plus the
 * two ways to keep it exact (action deltas and a full resync). The game stays
 * authoritative; this is only ever a cache of it.
 */
interface BankState {

	/** Everything in the account bank, item code → quantity, answered locally asap. */
	suspend fun contents(): Map<String, Int>

	/** The bank's gold balance, answered locally asap. */
	suspend fun gold(): Int

	/** Replace the local state with a full read of the account bank (the repair path). */
	suspend fun resync()

	/** One successful deposit: [items] and [gold] moved into the bank. */
	suspend fun deposited(items: List<SimpleItem>, gold: Int = 0)

	/** One successful withdrawal: [items] and [gold] left the bank. */
	suspend fun withdrawn(items: List<SimpleItem>, gold: Int = 0)
}

/**
 * The whole account bank, read from the game: all `/my/bank/items` pages
 * summed per code. A free read (no cooldown, no bank tile).
 */
suspend fun GameApi.readBankContents(): Map<String, Int> {
	val size = 100
	var page = 1
	val stock = mutableMapOf<String, Int>()
	while (true) {
		val result = docs.account.bankItems(page = page, size = size)
		result.data.forEach { stock.merge(it.code, it.quantity, Int::plus) }
		if (page >= result.pages) return stock
		page += 1
	}
}

/** The bank's gold balance, read from the game (free read, no bank tile). */
suspend fun GameApi.readBankGold(): Int = docs.account.bank().gold
