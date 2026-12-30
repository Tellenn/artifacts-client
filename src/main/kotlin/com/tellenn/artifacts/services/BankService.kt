package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.ITEM_NOT_FOUND_STATUS
import com.tellenn.artifacts.api.MISSING_ITEMS_STATUS
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.bank.BankState
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant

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

/** The bank's slowly-changing shape: capacity, expansions and the next expansion's price. */
data class BankShape(
	val slots: Int,
	val expansions: Int,
	val nextExpansionCost: Int,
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
 *
 * **Every visit restocks the travel stock** ([TravelStock]): a deposit never
 * takes more than [TravelStock.PER_KIND] carried teleport potions per kind
 * (the surplus feeds the shared reserve), and every mutating call ends by
 * topping each teleport kind back up from the bank (bank stock and free bag
 * units allowing). Any bank passage therefore leaves the character ready to
 * teleport, not only the task-completion one. With the inert
 * [ConsumableCatalog.Empty] (tests) the top-up is a no-op.
 */
@Service
class BankService(
	private val gameApi: GameApi,
	private val state: BankState,
	private val catalog: ConsumableCatalog = ConsumableCatalog.Empty,
	private val clock: Clock = Clock.systemUTC(),
) {

	private val log = LoggerFactory.getLogger(BankService::class.java)

	/**
	 * How long a live bank-shape read stays fresh. Slots, expansions and the
	 * next cost only change when an expansion is bought ([buyExpansion]
	 * invalidates this right after), so reading them on every pass is pure
	 * quota burn (see docs/bugs.md).
	 */
	internal var shapeTtl: Duration = Duration.ofMinutes(10)

	/** One `GET my/bank` answer, kept for [shapeTtl]. */
	private data class CachedShape(val at: Instant, val shape: BankShape)

	@Volatile
	private var cachedShape: CachedShape? = null

	/**
	 * Everything currently in the account bank, as item code → total
	 * quantity, answered from the local bank state.
	 */
	suspend fun contents(): Map<String, Int> = state.contents()

	/** The account bank's gold balance, answered from the local bank state. */
	suspend fun gold(): Int = state.gold()

	/**
	 * The account bank's capacity, expansions and next expansion cost,
	 * answered from a short-lived cache: a live read only happens on the first
	 * call, after [shapeTtl], or after an expansion was bought.
	 */
	suspend fun shape(): BankShape {
		val now = clock.instant()
		cachedShape?.let { if (Duration.between(it.at, now) < shapeTtl) return it.shape }
		val bank = gameApi.docs.account.bank()
		val shape = BankShape(bank.slots, bank.expansions, bank.nextExpansionCost)
		cachedShape = CachedShape(now, shape)
		return shape
	}

	/**
	 * Buy the next bank expansion (20 slots): withdraw its [price] from the
	 * bank onto the character, then buy it at the bank. The caller decides
	 * whether to expand and already checked the bank can pay. Returns the
	 * post-purchase character.
	 */
	suspend fun buyExpansion(character: Character, price: Int): Character {
		var current = withdrawGold(character, price)
		val bought = guarded { gameApi.actions.bank.buyExpansion(current.name) }
		// The purchase changed the slots and the next cost: the cached shape is stale.
		cachedShape = null
		current = bought.character
		log.info("{} bought a bank expansion for {} gold.", current.name, bought.transaction.price)
		return current
	}

	/**
	 * Deposit the whole inventory, then all the gold; each step is skipped
	 * when there is nothing to deposit. [depositGold] false keeps the gold on
	 * the character (a gather trip only needs the bag emptied, and carried
	 * gold may be what a bank's access condition asks for). [keep] is a set of
	 * item codes left in the bag; the travel stock stays too (up to
	 * [TravelStock.PER_KIND] per kind). Returns the post-deposit character,
	 * topped up from the bank.
	 */
	suspend fun depositAll(character: Character, depositGold: Boolean = true, keep: Set<String> = emptySet()): Character {
		val current = deposit(character, depositGold, keep)
		return topUpTravelStock(current)
	}

	/** The raw deposit: no travel-stock top-up (the public call wraps it). */
	private suspend fun deposit(character: Character, depositGold: Boolean, keep: Set<String>): Character {
		var current = character
		val carried = depositPayload(character, keep)
		if (carried.isNotEmpty()) {
			val deposit = guarded {
				gameApi.actions.bank.depositItem(
					character.name,
					carried,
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
	 * What one deposit sends: every occupied slot, except the [keep] codes
	 * and the travel stock, of which only [TravelStock.PER_KIND] units per
	 * kind stay in the bag (the surplus feeds the shared bank reserve).
	 */
	private suspend fun depositPayload(character: Character, keep: Set<String>): List<SimpleItem> {
		val travel = travelStock()
		val keptTravel = mutableMapOf<String, Int>()
		return character.inventory.filter { it.isOccupied }.mapNotNull { slot ->
			if (slot.code in keep) return@mapNotNull null
			if (slot.code !in travel) return@mapNotNull SimpleItem(slot.code, slot.quantity)
			val already = keptTravel[slot.code] ?: 0
			val kept = (TravelStock.PER_KIND - already).coerceIn(0, slot.quantity)
			keptTravel[slot.code] = already + kept
			(slot.quantity - kept).takeIf { it > 0 }?.let { SimpleItem(slot.code, it) }
		}
	}

	/**
	 * Take [items] from the bank into the character's inventory, then top the
	 * travel stock up. When the bag lacks room for the withdrawn units, the
	 * carried inventory is deposited first (gold and [keep] stay): a withdraw
	 * on a full bag is the 497 the loops kept retrying, and the character is
	 * at the bank anyway. A request larger than the bag can ever hold fails
	 * loudly here, before the API call. Returns the post-withdraw character.
	 */
	suspend fun withdraw(character: Character, items: List<SimpleItem>, keep: Set<String> = emptySet()): Character {
		val after = withdrawItems(character, items, keep)
		return topUpTravelStock(after)
	}

	/** The raw withdrawal: no travel-stock handling (the public call wraps it). */
	private suspend fun withdrawItems(character: Character, items: List<SimpleItem>, keep: Set<String>): Character {
		val ready = makeRoom(character, items, keep)
		val withdraw = try {
			guarded { gameApi.actions.bank.withdrawItem(ready.name, items) }
		} catch (failure: GameApiException) {
			// The game says the bank lacks the stock: another character withdrew
			// it since the caller's read — 478 answers "some, but not enough"
			// (missing required item(s)), 404 "item not found" when the last
			// copy is gone and the bank holds none of the code. guarded already
			// resynced the local state, so the caller can decide with fresh
			// numbers.
			if (failure.statusCode == MISSING_ITEMS_STATUS || failure.statusCode == ITEM_NOT_FOUND_STATUS) {
				throw BankStockShortfall(items, failure)
			}
			throw failure
		}
		state.withdrawn(withdraw.items)
		return withdraw.character
	}

	/** Withdraw [quantity] gold from the bank, then top the travel stock up. Returns the post-withdraw character. */
	suspend fun withdrawGold(character: Character, quantity: Int): Character {
		val withdraw = guarded { gameApi.actions.bank.withdrawGold(character.name, quantity) }
		state.withdrawn(emptyList(), quantity)
		return topUpTravelStock(withdraw.character)
	}

	/** The teleport codes that never leave the bag at the bank. */
	private suspend fun travelStock(): Set<String> = catalog.teleportPotions().keys

	/**
	 * Top the travel stock back up from the bank: every teleport kind to
	 * [TravelStock.PER_KIND], clamped by the bank stock and the free bag
	 * units. Best-effort: with nothing missing the character is returned
	 * untouched.
	 */
	private suspend fun topUpTravelStock(character: Character): Character {
		val stock = catalog.teleportPotions()
		if (stock.isEmpty()) return character
		val carried = character.inventory.filter { it.isOccupied }
			.groupBy({ it.code }, { it.quantity })
			.mapValues { (_, quantities) -> quantities.sum() }
		val banked = state.contents()
		var room = InventoryFill.freeSlots(character)
		val wanted = mutableListOf<SimpleItem>()
		for (code in stock.keys) {
			if (room <= 0) break
			val missing = TravelStock.PER_KIND - (carried[code] ?: 0)
			val quantity = minOf(missing, banked[code] ?: 0, room)
			if (quantity > 0) {
				wanted += SimpleItem(code, quantity)
				room -= quantity
			}
		}
		if (wanted.isEmpty()) return character
		log.info(
			"{}: topping the travel stock up: {}.",
			character.name, wanted.joinToString { "${it.quantity} ×\"${it.code}\"" },
		)
		// Best-effort: another character may empty the bank between the read
		// and the withdraw. The state is resynced by the failed call; the
		// visit itself succeeded, so it must not fail over an optional top-up.
		return try {
			withdrawItems(character, wanted, keep = stock.keys)
		} catch (shortfall: BankStockShortfall) {
			character
		}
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
		val ready = deposit(character, depositGold = false, keep = keep)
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
