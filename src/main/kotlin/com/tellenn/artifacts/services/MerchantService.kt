package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.npc.NpcTransactionActionData
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.SimpleItem
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

/** One NPC listing that sells [code]: which merchant, for how much, in which [currency]. */
data class MerchantOffer(
	val code: String,
	val npc: String,
	val currency: String,
	val unitPrice: Int,
) {
	/** What [quantity] units cost. */
	fun total(quantity: Int): Int = unitPrice * quantity
}

/**
 * Merchant trading (roadmap #11): finding the NPCs that sell an item and
 * running one purchase errand.
 *
 * A purchase is deliberate and complete: withdraw the missing currency from
 * the bank, travel to the merchant's tile, buy, then bank the purchase (the
 * bank-first crafting path expects the materials there). Merchants with no
 * reachable tile right now (temporary event merchants outside their event)
 * simply yield no purchase.
 *
 * Currency is whatever the listing asks for — [`gold`][GOLD] or an item
 * code — **except task coins**: those are the task master's alone (the
 * owner's doctrine, 2026-12), so a tasks-coin listing is never offered and
 * never bought. Affordability is checked against everything the character
 * can pay with, carried plus banked; earning a missing currency is the
 * caller's business ([CraftProgressionService] grinds gatherable currency
 * items before retrying the purchase).
 */
@Service
class MerchantService(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
) {

	private val log = LoggerFactory.getLogger(MerchantService::class.java)

	/**
	 * Merchants whose tile the game refused with 496 "Conditions not met" in
	 * this process (an achievement gate the character snapshot cannot answer,
	 * e.g. the tasks trader behind `tasks_farmer`): never walked to again
	 * until a restart re-evaluates them.
	 */
	private val refusedMerchants: MutableSet<String> = ConcurrentHashMap.newKeySet()

	/**
	 * One page of NPC item listings, optionally filtered by item [code],
	 * merchant [npc] or [currency] — the front-end's merchant browser.
	 */
	suspend fun items(
		code: String? = null,
		npc: String? = null,
		currency: String? = null,
		page: Int = 1,
		size: Int = 100,
	): DataPage<NPCItem> =
		gameApi.docs.npcs.getAllItems(code = code, npc = npc, currency = currency, page = page, size = size)

	/** The listing of [code] at the merchant [npc], if that merchant sells it. */
	suspend fun offer(npc: String, code: String): MerchantOffer? =
		offers(code).firstOrNull { it.npc == npc }

	/** Every listing of one merchant, following pagination (both its sells and its buys). */
	suspend fun itemsOf(npc: String): List<NPCItem> {
		val size = 100
		val first = gameApi.docs.npcs.getItems(npc, page = 1, size = size)
		val rest = (2..first.pages).flatMap { page ->
			gameApi.docs.npcs.getItems(npc, page = page, size = size).data
		}
		return first.data + rest
	}

	/** Sell [quantity] of [code] to the merchant on the character's tile; the transaction and the post-action character. */
	suspend fun sell(character: Character, code: String, quantity: Int): NpcTransactionActionData =
		gameApi.actions.npc.sell(character.name, code, quantity)

	/**
	 * One sell errand (the manual order, #12): bank everything, withdraw
	 * [quantity] of [code], travel to the merchant [npc], sell it and bank the
	 * proceeds. Returns the transaction summary; null when the merchant has no
	 * reachable tile right now or the game refuses its tile (a locked access).
	 * Fails loudly when the merchant does not buy [code] or the bank cannot
	 * cover the quantity.
	 */
	suspend fun sellErrand(character: Character, npc: String, code: String, quantity: Int): String? {
		require(quantity > 0) { "Cannot sell $quantity × \"$code\": the quantity must be positive." }
		check(itemsOf(npc).any { it.code == code && it.sellPrice != null }) {
			"The merchant \"$npc\" does not buy \"$code\"."
		}
		var current = character
		// No tile is an expected world state (a temporary merchant outside its
		// event), not a failure; game/HTTP errors still propagate.
		val tile = merchantTile(current, npc) ?: run {
			log.info("{}: no merchant tile for \"{}\" right now — cannot sell \"{}\".", current.name, npc, code)
			return null
		}
		current = movement.moveToNearestAvailableBank(current)
		current = bank.depositAll(current)
		current = bank.withdraw(current, listOf(SimpleItem(code, quantity)))
		current = moveToMerchant(current, npc, tile) ?: return null
		val sold = sell(current, code, quantity)
		log.info(
			"{} sold {} ×\"{}\" to \"{}\" for {} {}.",
			current.name, sold.transaction.quantity, sold.transaction.code, npc,
			sold.transaction.totalPrice, sold.transaction.currency,
		)
		current = movement.moveToNearestAvailableBank(sold.character)
		bank.depositAll(current)
		return "${sold.transaction.quantity} ×\"${sold.transaction.code}\" sold to \"$npc\" " +
			"for ${sold.transaction.totalPrice} ${sold.transaction.currency}"
	}

	/** Every NPC listing selling [code], cheapest first, following pagination. */
	suspend fun offers(code: String): List<MerchantOffer> {
		val size = 100
		val first = gameApi.docs.npcs.getAllItems(code = code, page = 1, size = size)
		val rest = (2..first.pages).flatMap { page ->
			gameApi.docs.npcs.getAllItems(code = code, page = page, size = size).data
		}
		return (first.data + rest)
			.mapNotNull { listing ->
				val price = listing.buyPrice ?: return@mapNotNull null
				// Task coins are NEVER a merchant currency (the owner's doctrine,
				// 2026-12): the tasks trader's listings stay invisible to every
				// purchase path — coins are spent at the task master's exchange
				// alone (see TaskExchangeService).
				if (listing.currency == TaskService.TASKS_COIN) return@mapNotNull null
				MerchantOffer(code = listing.code, npc = listing.npc, currency = listing.currency, unitPrice = price)
			}
			.sortedBy { it.unitPrice }
	}

	/**
	 * The offer to use for [quantity]: the cheapest one the character can
	 * already pay for, or the cheapest listing when none is affordable (the
	 * caller may then grind the currency).
	 */
	suspend fun offerFor(character: Character, code: String, quantity: Int): MerchantOffer? {
		// A merchant the game refused this process is not offered again: the
		// material waits for a restart (or another seller) instead of a
		// pointless walk.
		val offers = offers(code).filter { it.npc !in refusedMerchants }
		if (offers.isEmpty()) return null
		val stock = stock(character)
		return offers.firstOrNull { (stock[it.currency] ?: 0) >= it.total(quantity) } ?: offers.first()
	}

	/** How much more of the offer's currency is needed, carried or banked; null when covered. */
	suspend fun currencyShortfall(character: Character, offer: MerchantOffer, quantity: Int): Pair<String, Int>? {
		val have = stock(character)[offer.currency] ?: 0
		val need = offer.total(quantity)
		return if (have < need) offer.currency to (need - have) else null
	}

	/**
	 * Run one purchase: withdraw the missing currency at the bank, travel to
	 * the merchant, buy [quantity] of the offer's item and bank it. Null when
	 * the merchant has no reachable tile right now or the game refuses its
	 * tile (a locked access, remembered for the process).
	 */
	suspend fun buy(character: Character, offer: MerchantOffer, quantity: Int): Character? {
		check(offer.currency != TaskService.TASKS_COIN) {
			"task coins are never spent at a merchant (the owner's doctrine): " +
				"\"${offer.code}\" is sold for ${offer.unitPrice} tasks coins at \"${offer.npc}\""
		}
		if (offer.npc in refusedMerchants) return null
		var current = character
		// No tile is an expected world state (a temporary merchant outside its
		// event), not a failure; game/HTTP errors still propagate.
		val tile = merchantTile(current, offer.npc) ?: run {
			log.info(
				"{}: no merchant tile for \"{}\" right now — cannot buy \"{}\".",
				current.name, offer.npc, offer.code,
			)
			return null
		}

		val shortfall = offer.total(quantity) - current.carried(offer.currency)
		if (shortfall > 0) {
			current = movement.moveToNearest(current, MapContentType.BANK)
			current = if (offer.currency == GOLD) {
				bank.withdrawGold(current, shortfall)
			} else {
				bank.withdraw(current, listOf(SimpleItem(offer.currency, shortfall)))
			}
		}

		current = moveToMerchant(current, offer.npc, tile) ?: return null
		current = gameApi.actions.npc.buy(current.name, offer.code, quantity).character
		log.info(
			"{} bought {} ×\"{}\" from \"{}\" for {} {}.",
			current.name, quantity, offer.code, offer.npc, offer.total(quantity), offer.currency,
		)
		current = movement.moveToNearest(current, MapContentType.BANK)
		return bank.depositAll(current)
	}

	/** Everything the character can pay with right now: carried plus banked (items and gold). */
	private suspend fun stock(character: Character): Map<String, Int> {
		val stock = mutableMapOf<String, Int>()
		stock[GOLD] = bank.gold() + character.gold
		bank.contents().forEach { (code, quantity) -> stock.merge(code, quantity, Int::plus) }
		character.inventory.filter { it.isOccupied }.forEach { stock.merge(it.code, it.quantity, Int::plus) }
		return stock
	}

	private fun Character.carried(currency: String): Int =
		if (currency == GOLD) {
			gold
		} else {
			inventory.filter { it.isOccupied && it.code == currency }.sumOf { it.quantity }
		}

	/** The nearest tile of merchant [npc], null when the world has none. */
	private suspend fun merchantTile(character: Character, npc: String): GameMap? =
		try {
			movement.nearestTile(character, MapContentType.NPC, npc)
		} catch (missing: IllegalStateException) {
			null
		}

	/**
	 * Move to [tile], the merchant's tile; null when the game refuses the
	 * entry with 496 "Conditions not met" (a gate the character snapshot
	 * cannot answer, e.g. an achievement). [npc] is then remembered as refused
	 * for the process: the caller gives up on the purchase instead of failing
	 * its whole pass and retrying the same walk forever.
	 */
	private suspend fun moveToMerchant(character: Character, npc: String, tile: GameMap): Character? =
		try {
			movement.moveTo(character, tile)
		} catch (refused: GameApiException) {
			if (refused.statusCode != CONDITIONS_NOT_MET) throw refused
			refusedMerchants += npc
			log.info(
				"{}: the \"{}\" merchant is locked ({}) — skipping it until restart.",
				character.name, npc, refused.message,
			)
			null
		}

	companion object {
		/** The currency code of gold payments. */
		const val GOLD = "gold"

		/** The game's "conditions not met" status (map access, transitions, item usage). */
		private const val CONDITIONS_NOT_MET = 496
	}
}
