package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.shared.SimpleItem
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

/**
 * Merchant selling (roadmap #11): what the bank holds that a merchant wants
 * and no craft uses, and the selling errand itself.
 *
 * "Used in no craft" is the catalog's answer: an item is kept when some
 * item's recipe lists it as a material (`/items?craft_material=<code>`),
 * cached per code. Only one item code is sold per pass (a bank stack can be
 * large, and the event lane runs again while the merchant is there); the next
 * pass continues with the rest.
 */
@Service
class MerchantTradingService(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val merchant: MerchantService,
) {

	private val log = LoggerFactory.getLogger(MerchantTradingService::class.java)

	/** Craft-material answers, cached: the catalog is static per process. */
	private val usedInCraft = ConcurrentHashMap<String, Boolean>()

	/** True when some item's recipe consumes [code]. */
	suspend fun isUsedInCraft(code: String): Boolean {
		usedInCraft[code]?.let { return it }
		val used = gameApi.docs.items.getAll(craftMaterial = code, page = 1, size = 1).data.isNotEmpty()
		usedInCraft[code] = used
		return used
	}

	/** Bank items the merchant [npc] buys that no craft uses, code → banked quantity. */
	suspend fun unusedSellableAt(npc: String): Map<String, Int> {
		val bought = merchant.itemsOf(npc)
			.filter { it.sellPrice != null }
			.map { it.code }
			.toSet()
		if (bought.isEmpty()) return emptyMap()
		val sellable = mutableMapOf<String, Int>()
		for ((code, quantity) in bank.contents()) {
			if (code !in bought || isUsedInCraft(code)) continue
			sellable[code] = quantity
		}
		return sellable
	}

	/**
	 * One selling pass at [npc] (whose tile [tile] is): bank everything, take
	 * the largest unused stack the merchant buys (at most one unit per
	 * inventory slot, so it always fits), sell it, bank the proceeds.
	 */
	suspend fun sellUnused(character: Character, npc: String, tile: GameMap): Character {
		var current = movement.moveToNearestAvailableBank(character)
		current = bank.depositAll(current)
		val sellable = unusedSellableAt(npc)
		if (sellable.isEmpty()) {
			log.info("{}: the bank holds nothing \"{}\" buys and no craft uses.", current.name, npc)
			return current
		}
		val (code, banked) = sellable.maxBy { it.value }
		val quantity = minOf(banked, current.inventoryMaxItems)
		current = bank.withdraw(current, listOf(SimpleItem(code, quantity)))
		current = movement.travelTo(current, tile)
		current = merchant.sell(current, code, quantity).character
		log.info("{} sold {} ×\"{}\" to the \"{}\" merchant.", current.name, quantity, code, npc)
		current = movement.moveToNearestAvailableBank(current)
		return bank.depositAll(current)
	}
}
