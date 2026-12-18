package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.SimpleItem
import kotlinx.coroutines.CancellationException
import org.springframework.stereotype.Service

/**
 * One operator errand on the shared bank: withdraw a quantity of one item onto
 * a crew member, then destroy or use it there (roadmap #12 follow-up).
 *
 * The game has no bank-level destroy or use action, so the errand is always
 * the same round trip: walk to an available bank, deposit everything (a clean
 * bag and exact counts), refuse when the bag cannot hold the requested units,
 * re-check the bank stock, withdraw exactly the confirmed quantity, run the
 * character action, and - on any failure - put the withdrawn units back.
 *
 * **No unit is lost or duplicated**: a failed action is never retried (a use
 * could double-apply), the recovery re-banks from the character's latest known
 * state, and when even that fails the error names the units left in the bag.
 */
@Service
class BankItemActionService(
	private val gameApi: GameApi,
	private val bank: BankService,
	private val movement: MovementService,
) {

	/** Which character action ends the errand. */
	enum class Action { DESTROY, USE }

	/** One completed errand: what was done, to what, by whom and its one-line summary. */
	data class BankItemErrand(
		val action: Action,
		val code: String,
		val quantity: Int,
		val runner: String,
		val summary: String,
	)

	/** Destroy [quantity] units of [code] from the bank. */
	suspend fun destroy(character: Character, code: String, quantity: Int): BankItemErrand =
		errand(character, code, quantity, Action.DESTROY)

	/** Use [quantity] units of [code] from the bank on [character]. */
	suspend fun use(character: Character, code: String, quantity: Int): BankItemErrand =
		errand(character, code, quantity, Action.USE)

	private suspend fun errand(character: Character, code: String, quantity: Int, action: Action): BankItemErrand {
		var current = movement.moveToNearestAvailableBank(character)
		current = bank.depositAll(current)

		val room = InventoryFill.freeSlots(current)
		check(room >= quantity) { "only $room of $quantity unit(s) fit in \"${current.name}\"'s bag" }
		val stock = bank.contents()[code] ?: 0
		check(stock >= quantity) { "the bank holds $stock of the requested $quantity ×\"$code\"" }

		// The withdraw is the authority: a concurrent bank action can consume the
		// stock between the check and the call, and the game then refuses it.
		val carrying = try {
			bank.withdraw(current, listOf(SimpleItem(code, quantity)))
		} catch (shortfall: BankStockShortfall) {
			val remaining = bank.contents()[code] ?: 0
			error("the bank holds $remaining of the requested $quantity ×\"$code\"")
		}

		val summary = try {
			act(carrying, code, quantity, action)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (failure: Exception) {
			recover(carrying, code, failure)
			throw failure
		}
		return BankItemErrand(action, code, quantity, current.name, summary)
	}

	/** Run the character action once; returns the summary reported on success. */
	private suspend fun act(character: Character, code: String, quantity: Int, action: Action): String =
		when (action) {
			Action.DESTROY -> gameApi.actions.characters.delete(character.name, code, quantity).let {
				"destroyed ${it.item.quantity} ×\"${it.item.code}\""
			}

			Action.USE -> gameApi.actions.characters.use(character.name, code, quantity).let {
				val hp = if (it.character.hp != character.hp) " (hp ${character.hp} → ${it.character.hp})" else ""
				"used $quantity ×\"${it.item.code}\"$hp"
			}
		}

	/**
	 * A failed action leaves the withdrawn units in the bag: deposit them back
	 * from the character's latest known state (a fresh read when possible, the
	 * pre-action snapshot otherwise). When even that deposit fails, replace the
	 * action's failure with one that names what is left and where.
	 */
	private suspend fun recover(withdrawn: Character, code: String, failure: Exception) {
		val latest = try {
			gameApi.docs.characters.get(withdrawn.name)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (_: Exception) {
			withdrawn
		}
		try {
			bank.depositAll(latest)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (rebank: Exception) {
			val left = InventoryFill.carried(latest, code)
			error("${failure.message}; $left ×\"$code\" left in \"${latest.name}\"'s bag: ${rebank.message}")
		}
	}
}
