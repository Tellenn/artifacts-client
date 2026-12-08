package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.command.GeAction
import com.tellenn.artifacts.command.GeCommand
import com.tellenn.artifacts.command.GeTaskReport
import com.tellenn.artifacts.command.GeTaskState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MovementService
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant

/**
 * Manual Grand Exchange tasks (roadmap #10): the GE is never autonomous job
 * logic. The front-end posts a [GeCommand]; it is queued for the alchemist,
 * whose interrupt flag makes the running pass unwind so the next one runs the
 * task at the Manual priority ([com.tellenn.artifacts.engine.JobEngine]).
 *
 * One task per pass, fire-and-forget (a queued task does not survive a
 * restart, #12). A task's pass: fresh character, release any work-chunk lock
 * the interrupted pass held, bank everything, withdraw what the action needs
 * (gold for buys, items for sells), travel to a GE tile, run the action, bank
 * the proceeds.
 *
 * Every task is reported ([GeTaskReport], served by the command API): QUEUED
 * on submission, RUNNING while it executes, then DONE with the transaction
 * summary or FAILED with the cause. **No retry**: a failed task is reported
 * and dropped, the job resumes on the next pass.
 */
@Service
class GeTaskService(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val bus: InterCharacterBus,
	private val interrupts: InterruptFlag,
) {

	/** A submitted task waiting for the alchemist's next pass. */
	private data class Queued(val id: Long, val command: GeCommand)

	private val pending = ArrayDeque<Queued>()
	private val reports = ArrayList<GeTaskReport>()
	private var nextId = 1L
	private val lock = Any()

	/** Queue [command] for the alchemist, report it QUEUED and interrupt her current pass. */
	fun submit(command: GeCommand): GeTaskReport {
		val report = synchronized(lock) {
			val id = nextId++
			pending.addLast(Queued(id, command))
			GeTaskReport(id = id, command = command, state = GeTaskState.QUEUED, submittedAt = Instant.now())
				.also { record(it) }
		}
		interrupts.request(ALCHEMIST.name, INTERRUPT_REASON)
		return report
	}

	/** The recent tasks, newest first: queued, running and finished with their outcome. */
	fun reports(): List<GeTaskReport> = synchronized(lock) { reports.asReversed().toList() }

	/**
	 * One manual step for [name]: runs the oldest queued task when [name] is
	 * the alchemist. False when there is nothing to do (the job pass runs).
	 */
	suspend fun step(name: String): Boolean {
		if (name != ALCHEMIST.name) return false
		val queued = synchronized(lock) { pending.removeFirstOrNull() } ?: return false
		interrupts.clear(name) // this pass is the interrupt's destination
		update(queued.id) { it.copy(state = GeTaskState.RUNNING) }
		try {
			val detail = run(queued.command)
			update(queued.id) { it.copy(state = GeTaskState.DONE, detail = detail, finishedAt = Instant.now()) }
		} catch (cancelled: CancellationException) {
			update(queued.id) { it.copy(state = GeTaskState.FAILED, detail = "cancelled", finishedAt = Instant.now()) }
			throw cancelled
		} catch (interrupted: PassInterrupted) {
			update(queued.id) {
				it.copy(state = GeTaskState.FAILED, detail = "interrupted: ${interrupted.reason}", finishedAt = Instant.now())
			}
			throw interrupted
		} catch (failure: Exception) {
			// No retry policy: a failed manual task is reported and dropped; the job resumes.
			log.error("{}: manual GE task {} failed: {}", name, queued.id, failure.message, failure)
			update(queued.id) { it.copy(state = GeTaskState.FAILED, detail = causeOf(failure), finishedAt = Instant.now()) }
		}
		return true
	}

	private suspend fun run(command: GeCommand): String {
		val name = ALCHEMIST.name
		var character = gameApi.docs.characters.get(name)
		bus.lockedBy(name)?.let { bus.release(it.id) } // an interrupted chunk is unclaimed, not orphaned
		log.info("{} runs the manual GE task: {}", name, command)
		character = movement.moveToNearestAvailableBank(character)
		character = bank.depositAll(character)
		character = prepare(character, command)
		character = movement.moveToNearest(character, MapContentType.GRAND_EXCHANGE)
		val (after, detail) = execute(character, command)
		character = movement.moveToNearestAvailableBank(after)
		bank.depositAll(character)
		log.info("{}: manual GE task done: {}", name, detail)
		return detail
	}

	/**
	 * Withdraw what the action needs, the character being freshly banked:
	 * the order's gold for buys, the sold items for sells. What the bank
	 * cannot give is the game's refusal to raise (no pre-check, #10).
	 */
	private suspend fun prepare(character: Character, command: GeCommand): Character {
		val quantity = command.quantity ?: 0
		return when (command.action) {
			GeAction.BUY -> {
				val order = gameApi.docs.grandExchange.getOrder(command.orderId!!)
				bank.withdrawGold(character, order.price * quantity)
			}

			GeAction.FILL -> {
				val order = gameApi.docs.grandExchange.getOrder(command.orderId!!)
				bank.withdraw(character, listOf(SimpleItem(code = order.code, quantity = quantity)))
			}

			GeAction.CREATE_BUY -> bank.withdrawGold(character, command.price!! * quantity)

			GeAction.CREATE_SELL ->
				bank.withdraw(character, listOf(SimpleItem(code = command.code!!, quantity = quantity)))

			GeAction.CANCEL -> character
		}
	}

	/** Run the GE action; returns the post-action character and the transaction summary. */
	private suspend fun execute(character: Character, command: GeCommand): Pair<Character, String> {
		val name = character.name
		val ge = gameApi.actions.grandExchange
		return when (command.action) {
			GeAction.BUY -> ge.buy(name, command.orderId!!, command.quantity!!).let {
				it.character to "bought ${it.order.quantity} ×\"${it.order.code}\" for ${it.order.totalPrice} gold"
			}

			GeAction.FILL -> ge.fill(name, command.orderId!!, command.quantity!!).let {
				it.character to "sold ${it.order.quantity} ×\"${it.order.code}\" for ${it.order.totalPrice} gold"
			}

			GeAction.CREATE_BUY -> ge.createBuyOrder(name, command.code!!, command.quantity!!, command.price!!).let {
				it.character to
					"buy order ${it.order.id}: ${it.order.quantity} ×\"${it.order.code}\" at ${it.order.price} gold/unit"
			}

			GeAction.CREATE_SELL -> ge.createSellOrder(name, command.code!!, command.quantity!!, command.price!!).let {
				it.character to
					"sell order ${it.order.id}: ${it.order.quantity} ×\"${it.order.code}\" at ${it.order.price} gold/unit"
			}

			GeAction.CANCEL -> ge.cancel(name, command.orderId!!).let {
				it.character to "cancelled order ${it.order.id}"
			}
		}
	}

	/** The API's cause when it gave one, the exception's otherwise. */
	private fun causeOf(failure: Throwable): String = when (failure) {
		is GameApiException -> buildString {
			append("HTTP ").append(failure.statusCode)
			failure.error?.let { append(" (").append(it.code).append("): ").append(it.message) }
		}
		else -> failure.message ?: failure.javaClass.simpleName
	}

	/** Append one report, keeping the newest [HISTORY] only. Call under [lock]. */
	private fun record(report: GeTaskReport) {
		reports.add(report)
		while (reports.size > HISTORY) reports.removeAt(0)
	}

	/** Patch the report [id] in place. */
	private fun update(id: Long, change: (GeTaskReport) -> GeTaskReport) = synchronized(lock) {
		val index = reports.indexOfLast { it.id == id }
		if (index >= 0) reports[index] = change(reports[index])
		Unit
	}

	companion object {
		/** The manual GE runner: always the alchemist (#10). */
		private val ALCHEMIST = checkNotNull(CharacterRoster.byRole(CharacterRole.ALCHEMIST_COOK))

		/** The interrupt reason a queued GE task carries (consumed by the timegate). */
		const val INTERRUPT_REASON = "grand exchange"

		/** Finished/queued tasks the report keeps. */
		const val HISTORY = 50

		private val log = LoggerFactory.getLogger(GeTaskService::class.java)
	}
}
