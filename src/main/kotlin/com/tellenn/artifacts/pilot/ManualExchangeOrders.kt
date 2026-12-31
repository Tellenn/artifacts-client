package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.command.GeAction
import com.tellenn.artifacts.command.ManualCommand
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MovementService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The manual grand-exchange order (audit Phase 2b): fresh character, bank
 * everything, withdraw what the action needs (gold for buys, items for
 * sells), travel to an exchange, run it, bank the proceeds.
 *
 * The lane ([ManualTaskService]) owns queueing, routing and reports; this
 * class executes one [ManualCommand]'s GE action and returns the
 * transaction's summary.
 */
@Service
class ManualExchangeOrders(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
) {

	private val log = LoggerFactory.getLogger(ManualExchangeOrders::class.java)

	/** One manual GE action, banked on both ends. Returns the transaction's summary. */
	suspend fun grandExchange(character: Character, command: ManualCommand): String {
		log.info("{} runs the manual GE task: {}", character.name, command)
		var current = movement.moveToNearestAvailableBank(character)
		current = bank.depositAll(current)
		current = prepare(current, command)
		current = movement.moveToNearest(current, MapContentType.GRAND_EXCHANGE)
		val (after, detail) = execute(current, command)
		current = movement.moveToNearestAvailableBank(after)
		bank.depositAll(current)
		log.info("{}: manual GE task done: {}", current.name, detail)
		return detail
	}

	/**
	 * Withdraw what the action needs, the character being freshly banked:
	 * the order's gold for buys, the sold items for sells. What the bank
	 * cannot give is the game's refusal to raise (no pre-check, #10).
	 */
	private suspend fun prepare(character: Character, command: ManualCommand): Character {
		val action = checkNotNull(command.action)
		val quantity = command.quantity ?: 0
		return when (action) {
			GeAction.BUY -> {
				val order = gameApi.docs.grandExchange.getOrder(checkNotNull(command.orderId))
				bank.withdrawGold(character, order.price * quantity)
			}

			GeAction.FILL -> {
				val order = gameApi.docs.grandExchange.getOrder(checkNotNull(command.orderId))
				bank.withdraw(character, listOf(SimpleItem(code = order.code, quantity = quantity)))
			}

			GeAction.CREATE_BUY -> bank.withdrawGold(character, checkNotNull(command.price) * quantity)

			GeAction.CREATE_SELL ->
				bank.withdraw(character, listOf(SimpleItem(code = checkNotNull(command.code), quantity = quantity)))

			GeAction.CANCEL -> character
		}
	}

	/** Run the GE action; returns the post-action character and the transaction summary. */
	private suspend fun execute(character: Character, command: ManualCommand): Pair<Character, String> {
		val name = character.name
		val ge = gameApi.actions.grandExchange
		return when (checkNotNull(command.action)) {
			GeAction.BUY -> ge.buy(name, checkNotNull(command.orderId), checkNotNull(command.quantity)).let {
				it.character to "bought ${it.order.quantity} ×\"${it.order.code}\" for ${it.order.totalPrice} gold"
			}

			GeAction.FILL -> ge.fill(name, checkNotNull(command.orderId), checkNotNull(command.quantity)).let {
				it.character to "sold ${it.order.quantity} ×\"${it.order.code}\" for ${it.order.totalPrice} gold"
			}

			GeAction.CREATE_BUY ->
				ge.createBuyOrder(name, checkNotNull(command.code), checkNotNull(command.quantity), checkNotNull(command.price)).let {
					it.character to
						"buy order ${it.order.id}: ${it.order.quantity} ×\"${it.order.code}\" at ${it.order.price} gold/unit"
				}

			GeAction.CREATE_SELL ->
				ge.createSellOrder(name, checkNotNull(command.code), checkNotNull(command.quantity), checkNotNull(command.price)).let {
					it.character to
						"sell order ${it.order.id}: ${it.order.quantity} ×\"${it.order.code}\" at ${it.order.price} gold/unit"
				}

			GeAction.CANCEL -> ge.cancel(name, checkNotNull(command.orderId)).let {
				it.character to "cancelled order ${it.order.id}"
			}
		}
	}
}
