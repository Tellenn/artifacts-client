package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.command.MerchantCommand
import com.tellenn.artifacts.command.MerchantTaskReport
import com.tellenn.artifacts.command.MerchantTaskState
import com.tellenn.artifacts.command.causeOf
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.services.MovementService
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant

/**
 * Manual NPC merchant purchases (roadmap #11): the front-end posts a
 * [MerchantCommand]; it is queued for the alchemist, whose interrupt flag
 * makes the running pass unwind so the next one runs the purchase at the
 * Manual priority ([com.tellenn.artifacts.engine.JobEngine]).
 *
 * One purchase per pass, fire-and-forget (a queued task does not survive a
 * restart, #12). A purchase's pass: fresh character, release any work-chunk
 * lock the interrupted pass held, bank everything, then [MerchantService]
 * runs the errand (withdraw the listing's currency, travel, buy, bank the
 * purchase).
 *
 * Every purchase is reported ([MerchantTaskReport], served by the command
 * API): QUEUED on submission, RUNNING while it executes, then DONE with the
 * purchase summary or FAILED with the cause. **No retry**: a failed task is
 * reported and dropped, the job resumes on the next pass.
 */
@Service
class MerchantTaskService(
	private val gameApi: GameApi,
	private val merchant: MerchantService,
	private val movement: MovementService,
	private val bank: BankService,
	private val bus: InterCharacterBus,
	private val interrupts: InterruptFlag,
) {

	/** A submitted purchase waiting for the runner's next pass. */
	private data class Queued(val id: Long, val command: MerchantCommand)

	private val pending = ArrayDeque<Queued>()
	private val reports = ArrayList<MerchantTaskReport>()
	private var nextId = 1L
	private val lock = Any()

	/** Queue [command] for the runner, report it QUEUED and interrupt the current pass. */
	fun submit(command: MerchantCommand): MerchantTaskReport {
		val report = synchronized(lock) {
			val id = nextId++
			pending.addLast(Queued(id, command))
			MerchantTaskReport(id = id, command = command, state = MerchantTaskState.QUEUED, submittedAt = Instant.now())
				.also { record(it) }
		}
		interrupts.request(RUNNER.name, INTERRUPT_REASON)
		return report
	}

	/** The recent purchases, newest first: queued, running and finished with their outcome. */
	fun reports(): List<MerchantTaskReport> = synchronized(lock) { reports.asReversed().toList() }

	/**
	 * One manual step for [name]: runs the oldest queued purchase when [name]
	 * is the runner. False when there is nothing to do (the job pass runs).
	 */
	suspend fun step(name: String): Boolean {
		if (name != RUNNER.name) return false
		val queued = synchronized(lock) { pending.removeFirstOrNull() } ?: return false
		interrupts.clear(name) // this pass is the interrupt's destination
		update(queued.id) { it.copy(state = MerchantTaskState.RUNNING) }
		try {
			val detail = run(queued.command)
			update(queued.id) { it.copy(state = MerchantTaskState.DONE, detail = detail, finishedAt = Instant.now()) }
		} catch (cancelled: CancellationException) {
			update(queued.id) { it.copy(state = MerchantTaskState.FAILED, detail = "cancelled", finishedAt = Instant.now()) }
			throw cancelled
		} catch (interrupted: PassInterrupted) {
			update(queued.id) {
				it.copy(state = MerchantTaskState.FAILED, detail = "interrupted: ${interrupted.reason}", finishedAt = Instant.now())
			}
			throw interrupted
		} catch (failure: Exception) {
			// No retry policy: a failed manual task is reported and dropped; the job resumes.
			log.error("{}: manual merchant task {} failed: {}", name, queued.id, failure.message, failure)
			update(queued.id) {
				it.copy(state = MerchantTaskState.FAILED, detail = causeOf(failure), finishedAt = Instant.now())
			}
		}
		return true
	}

	private suspend fun run(command: MerchantCommand): String {
		val name = RUNNER.name
		var character = gameApi.docs.characters.get(name)
		bus.lockedBy(name)?.let { bus.release(it.id) } // an interrupted chunk is unclaimed, not orphaned
		val offer = merchant.offer(command.npc, command.code)
			?: error("no listing: \"${command.code}\" is not sold by \"${command.npc}\"")
		log.info("{} runs the manual merchant purchase: {}", name, command)
		character = movement.moveToNearestAvailableBank(character)
		character = bank.depositAll(character)
		merchant.buy(character, offer, command.quantity)
			?: error("the merchant \"${command.npc}\" has no reachable tile right now")
		val detail =
			"bought ${command.quantity} ×\"${command.code}\" from \"${command.npc}\" " +
				"for ${offer.total(command.quantity)} ${offer.currency}"
		log.info("{}: manual merchant purchase done: {}", name, detail)
		return detail
	}

	/** Append one report, keeping the newest [HISTORY] only. Call under [lock]. */
	private fun record(report: MerchantTaskReport) {
		reports.add(report)
		while (reports.size > HISTORY) reports.removeAt(0)
	}

	/** Patch the report [id] in place. */
	private fun update(id: Long, change: (MerchantTaskReport) -> MerchantTaskReport) = synchronized(lock) {
		val index = reports.indexOfLast { it.id == id }
		if (index >= 0) reports[index] = change(reports[index])
		Unit
	}

	companion object {
		/** The manual merchant runner: the alchemist, like the GE lane (#10). */
		private val RUNNER = checkNotNull(CharacterRoster.byRole(CharacterRole.ALCHEMIST_COOK))

		/** The interrupt reason a queued purchase carries (consumed by the timegate). */
		const val INTERRUPT_REASON = "merchant purchase"

		/** Queued/finished tasks the report keeps. */
		const val HISTORY = 50

		private val log = LoggerFactory.getLogger(MerchantTaskService::class.java)
	}
}
