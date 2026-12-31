package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.command.ManualCommand
import com.tellenn.artifacts.services.BankItemActionService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.services.MovementService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The manual orders that run a crew member's town errands (audit Phase
 * 2b): merchant sell/buy and the bank's use/destroy. All of them are the
 * trader's round trips — an NPC or the bank, never the field
 * ([ManualFieldOrders]) and never the exchange
 * ([ManualExchangeOrders]).
 *
 * Each method executes one [ManualCommand] against the fetched character
 * and returns the report's summary; the lane ([ManualTaskService]) owns
 * queueing, routing and reports.
 */
@Service
class ManualMarketOrders(
	private val merchant: MerchantService,
	private val movement: MovementService,
	private val bank: BankService,
	private val bankItems: BankItemActionService,
) {

	private val log = LoggerFactory.getLogger(ManualMarketOrders::class.java)

	/** Sell the ordered quantity to the merchant, banking the proceeds. */
	suspend fun sell(character: Character, command: ManualCommand): String {
		val npc = checkNotNull(command.npc)
		return merchant.sellErrand(character, npc, checkNotNull(command.code), checkNotNull(command.quantity))
			?: error("the merchant \"$npc\" has no reachable tile right now")
	}

	/** One merchant purchase: resolve the listing, bank first, then buy and bank the purchase. */
	suspend fun buy(character: Character, command: ManualCommand): String {
		val npc = checkNotNull(command.npc)
		val code = checkNotNull(command.code)
		val quantity = checkNotNull(command.quantity)
		val offer = merchant.offer(npc, code)
			?: error("no listing: \"$code\" is not sold by \"$npc\"")
		log.info("{} runs the manual merchant purchase: {}", character.name, command)
		var current = movement.moveToNearestAvailableBank(character)
		current = bank.depositAll(current)
		merchant.buy(current, offer, quantity)
			?: error("the merchant \"$npc\" has no reachable tile right now")
		return "bought $quantity ×\"$code\" from \"$npc\" for ${offer.total(quantity)} ${offer.currency}"
	}

	/**
	 * Withdraw the ordered units at the bank, then destroy or use them there.
	 * The service owns the round trip and the recovery; the order only reports
	 * its summary.
	 */
	suspend fun bankItem(character: Character, command: ManualCommand, destroy: Boolean): String {
		val code = checkNotNull(command.code)
		val quantity = checkNotNull(command.quantity)
		val errand = if (destroy) {
			bankItems.destroy(character, code, quantity)
		} else {
			bankItems.use(character, code, quantity)
		}
		return errand.summary
	}
}
