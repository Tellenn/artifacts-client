package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.MISSING_ITEMS_STATUS
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.bank.BankState
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The bank no longer holds the stock a [BankService.withdraw] asked for: a
 * concurrent bank action (another character's withdrawal) consumed it between
 * the caller's read and the call. The local bank state was already resynced
 * from the game when this is thrown, so callers can recover instead of
 * retrying the same impossible withdrawal.
 */
class BankStockShortfall(
	val requested: List<SimpleItem>,
	cause: GameApiException,
) : RuntimeException(
	"Bank stock shortfall: requested " +
		requested.joinToString { "${it.quantity} ×\"${it.code}\"" } +
		" (${cause.message})",
	cause,
)

/**
 * Bank operations — **at-bank only**: every call assumes the character stands
 * on a bank tile. Getting there is the caller's business ([MovementService]);
 * this service never moves anyone.
 *
 * Low-level: it calls the bank action API directly and returns the
 * post-action character data embedded in the responses. Reads ([contents],
 * [gold]) answer from the local bank state (roadmap #17) instead of the game;
 * every successful action keeps that state exact, and a failed one resyncs it
 * before the error propagates.
 */
@Service
class BankService(
	private val gameApi: GameApi,
	private val state: BankState,
) {

	private val log = LoggerFactory.getLogger(BankService::class.java)

	/**
	 * Everything currently in the account bank, as item code → total
	 * quantity, answered from the local bank state.
	 */
	suspend fun contents(): Map<String, Int> = state.contents()

	/** The account bank's gold balance, answered from the local bank state. */
	suspend fun gold(): Int = state.gold()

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
			val deposit = guarded {
				gameApi.actions.bank.depositItem(
					character.name,
					carried.map { SimpleItem(code = it.code, quantity = it.quantity) },
				)
			}
			state.deposited(deposit.items)
			current = deposit.character
		}
		if (depositGold && character.gold > 0) {
			val deposit = guarded { gameApi.actions.bank.depositGold(character.name, character.gold) }
			state.deposited(emptyList(), character.gold)
			current = deposit.character
		}
		return current
	}

	/**
	 * Take [items] from the bank into the character's inventory. When the bag
	 * lacks room for the withdrawn units, the carried inventory is deposited
	 * first (gold and [keep] stay): a withdraw on a full bag is the 497 the
	 * loops kept retrying, and the character is at the bank anyway. A request
	 * larger than the bag can ever hold fails loudly here, before the API
	 * call. Returns the post-withdraw character.
	 */
	suspend fun withdraw(character: Character, items: List<SimpleItem>, keep: Set<String> = emptySet()): Character {
		val ready = makeRoom(character, items, keep)
		val withdraw = try {
			guarded { gameApi.actions.bank.withdrawItem(ready.name, items) }
		} catch (failure: GameApiException) {
			// The game says the bank lacks the stock: another character withdrew
			// it since the caller's read. guarded already resynced the local
			// state, so the caller can decide with fresh numbers.
			if (failure.statusCode == MISSING_ITEMS_STATUS) throw BankStockShortfall(items, failure)
			throw failure
		}
		state.withdrawn(withdraw.items)
		return withdraw.character
	}

	/** Withdraw [quantity] gold from the bank. Returns the post-withdraw character. */
	suspend fun withdrawGold(character: Character, quantity: Int): Character {
		val withdraw = guarded { gameApi.actions.bank.withdrawGold(character.name, quantity) }
		state.withdrawn(emptyList(), quantity)
		return withdraw.character
	}

	/**
	 * Runs one bank call and, when it fails, repairs the local bank state
	 * before rethrowing: a failure is the one signal that the cache may have
	 * drifted from the game (it should not happen, but the game is
	 * authoritative).
	 */
	private suspend fun <T> guarded(call: suspend () -> T): T = try {
		call()
	} catch (e: CancellationException) {
		throw e
	} catch (e: Exception) {
		repairState()
		throw e
	}

	/**
	 * [character] with its bag deposited when it has no room for [items]
	 * (counted in item units, the game's capacity); the snapshot untouched
	 * otherwise. After making room, a request the bag still cannot hold fails
	 * loudly: sending it would only earn a 497 and a retry loop. Gold and
	 * [keep] are left on the character.
	 */
	private suspend fun makeRoom(character: Character, items: List<SimpleItem>, keep: Set<String>): Character {
		val needed = items.sumOf { it.quantity }
		if (InventoryFill.freeSlots(character) >= needed) return character
		val ready = depositAll(character, depositGold = false, keep = keep)
		check(InventoryFill.freeSlots(ready) >= needed) {
			"Cannot withdraw $needed unit(s) on \"${ready.name}\": the bag holds " +
				"${InventoryFill.occupied(ready)} of ${ready.inventoryMaxItems}."
		}
		return ready
	}

	private suspend fun repairState() {
		try {
			state.resync()
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			log.warn("Resyncing the bank state after a failed bank call also failed.", e)
		}
	}
}
