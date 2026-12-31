package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.api.causeOf
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.command.ManualCommand
import com.tellenn.artifacts.command.ManualOrder
import com.tellenn.artifacts.command.ManualTaskReport
import com.tellenn.artifacts.command.ManualTaskState
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.engine.ObjectiveKind
import com.tellenn.artifacts.engine.ObjectiveTracker
import com.tellenn.artifacts.engine.PassKind
import com.tellenn.artifacts.engine.PassLane
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import com.tellenn.artifacts.services.MaterialCostEstimator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/** What one order run produced: its final detail, or a wait for the crew's materials. */
data class ManualRunOutcome(val detail: String, val waiting: Boolean = false)

/**
 * Manual orders (roadmap #12): the front-end's way to steer the crew instead of
 * only reading it, and the one queue every manual errand goes through. An
 * order is queued for a crew member, whose interrupt flag unwinds the running
 * pass so the next one runs the order at the Manual priority
 * ([com.tellenn.artifacts.engine.JobEngine]).
 *
 * The lane owns the **queue, the reports and the routing**; what an order
 * actually does lives with its family (audit Phase 2b): the field orders
 * ([ManualFieldOrders] — gather, fight, group-up, grind, craft), the town
 * errands ([ManualMarketOrders] — merchant buy/sell, bank use/destroy) and
 * the grand exchange ([ManualExchangeOrders]).
 *
 * Routing follows the roster's division of labour, unless the order names a
 * [ManualCommand.character] to override it:
 *  - [ManualOrder.GATHER] → the gatherer of the resource's skill
 *    (mining → miner, woodcutting → woodworker, alchemy → alchemist; fishing
 *    has no role and falls back to the alchemist, the manual lane's odd-job
 *    runner);
 *  - [ManualOrder.FIGHT] / [ManualOrder.GRIND] → the fighter (a boss fight
 *    becomes a group-up call, the crew's boss path);
 *  - [ManualOrder.MERCHANT_SELL] / [ManualOrder.MERCHANT_BUY] /
 *    [ManualOrder.GRAND_EXCHANGE] → the alchemist, the crew's trader.
 *
 * One order per pass, fire-and-forget (a queued order does not survive a
 * restart, #12/#17), oldest first across every order kind. Every order is
 * reported ([ManualTaskReport], served by the command API): QUEUED on
 * submission, RUNNING while it executes, then DONE with a summary or FAILED
 * with the cause. **No retry**: a failed order is reported and dropped, the
 * job resumes on the next pass.
 */
@Service
class ManualTaskService(
	private val gameApi: GameApi,
	private val fieldOrders: ManualFieldOrders,
	private val marketOrders: ManualMarketOrders,
	private val exchangeOrders: ManualExchangeOrders,
	private val costs: MaterialCostEstimator,
	private val pool: WorkPool,
	private val interrupts: InterruptFlag,
	private val metrics: ArtifactsClientMetrics = ArtifactsClientMetrics.NONE,
	private val objectives: ObjectiveTracker? = null,
) : PassLane {

	/** The pass lane a queued manual order runs under. */
	override val kind: PassKind = PassKind.MANUAL

	/** Null: the manual lane publishes its own MANUAL objective and failure reports while its step runs. */
	override val label: String? = null

	/** A submitted order waiting for its runner's next pass. */
	private data class Queued(val id: Long, val order: ManualOrder, val command: ManualCommand, val runner: String)

	private val pending = ArrayDeque<Queued>()
	private val reports = ArrayList<ManualTaskReport>()

	/** Idempotency key → the order it submitted, oldest first (bounded like the report history). */
	private val submittedByKey = LinkedHashMap<String, Long>()
	private var nextId = 1L
	private val lock = Any()

	/**
	 * Queue [command] as [order] for its runner, report it QUEUED and
	 * interrupt the runner's current pass. Throws [IllegalArgumentException]
	 * for an invalid command, an unknown character override, or an order
	 * nothing can serve (an item no resource gathers).
	 *
	 * [idempotencyKey] makes a retried submission safe: a key already used
	 * replays the original order's report instead of queuing a second one (and
	 * reusing it for a different order is an error).
	 */
	suspend fun submit(
		order: ManualOrder,
		command: ManualCommand,
		idempotencyKey: String? = null,
	): ManualTaskReport {
		val valid = command.validated(order)
		val key = idempotencyKey?.takeIf { it.isNotBlank() }
		if (key != null) replay(key, order, valid)?.let { return it }
		val runner = runnerFor(order, valid)
		val report = synchronized(lock) {
			val id = nextId++
			pending.addLast(Queued(id, order, valid, runner))
			ManualTaskReport(
				id = id,
				order = order,
				command = valid,
				runner = runner,
				state = ManualTaskState.QUEUED,
				submittedAt = Instant.now(),
			).also { queued ->
				record(queued)
				if (key != null) remember(key, id)
			}
		}
		interrupts.request(runner, INTERRUPT_REASON)
		return report
	}

	/** The original report of [key], or null when the key is new; a different order under it is an error. */
	private fun replay(key: String, order: ManualOrder, command: ManualCommand): ManualTaskReport? = synchronized(lock) {
		val id = submittedByKey[key] ?: return null
		val original = reports.firstOrNull { it.id == id } ?: return null
		require(original.order == order && original.command == command) {
			"the idempotency key \"$key\" was already used for ${original.order.label()} order ${original.id}"
		}
		original
	}

	/** Bind [key] to [id] and drop the oldest bindings past the history. Call under [lock]. */
	private fun remember(key: String, id: Long) {
		submittedByKey[key] = id
		while (submittedByKey.size > HISTORY) {
			submittedByKey.remove(submittedByKey.keys.first())
		}
	}

	/** The recent orders, newest first: queued, running and finished with their outcome. */
	fun reports(): List<ManualTaskReport> = synchronized(lock) { reports.asReversed().toList() }

	/** One order's report by id, null when unknown (or already pruned from the history). */
	fun report(id: Long): ManualTaskReport? = synchronized(lock) { reports.firstOrNull { it.id == id } }

	/**
	 * Cancel queued order [id]: it leaves the queue, is reported CANCELLED and
	 * never runs. Null when it is not queued (unknown, running or already over)
	 * — a running errand cannot be safely aborted mid-action.
	 */
	fun cancel(id: Long): ManualTaskReport? {
		val cancelled = synchronized(lock) {
			val queued = pending.firstOrNull { it.id == id } ?: return null
			val index = reports.indexOfLast { it.id == id }
			if (index < 0) return null
			pending.remove(queued)
			reports[index] = reports[index].copy(
				state = ManualTaskState.CANCELLED,
				detail = "cancelled by the front-end",
				finishedAt = Instant.now(),
			)
			reports[index] to queued
		}
		val (report, queuedOrder) = cancelled
		val runner = queuedOrder.runner
		if (queuedOrder.order == ManualOrder.CRAFT) {
			// The crew must stop working a goal nobody wants: open chunks go,
			// a locked one finishes and banks.
			queuedOrder.command.code?.let { pool.releaseGoal(runner, it) }
		}
		// Nothing else waits for that runner: drop our interrupt (never another activity's).
		val stillWaiting = synchronized(lock) { pending.any { it.runner == runner } }
		if (!stillWaiting && interrupts.reasonOf(runner) == INTERRUPT_REASON) interrupts.clear(runner)
		return report
	}

	/**
	 * Wait for order [id] to end, at most [timeout]: the report as soon as it is
	 * DONE/FAILED, else the latest state when the timeout fires. Null when the
	 * id is unknown. Backs `?wait=true` on the report API.
	 */
	suspend fun await(id: Long, timeout: Duration = WAIT_TIMEOUT): ManualTaskReport? {
		if (report(id) == null) return null
		return withTimeoutOrNull(timeout) {
			var current = report(id)
			while (current != null && !current.state.isTerminal) {
				delay(WAIT_POLL)
				current = report(id)
			}
			current
		} ?: report(id)
	}

	/**
	 * One manual step for [name]: runs the oldest queued order routed to it.
	 * False when there is nothing to do (the job pass runs).
	 */
	override suspend fun step(name: String, objective: PassObjective): Boolean {
		val queued = synchronized(lock) {
			pending.firstOrNull { it.runner == name }?.also { pending.remove(it) }
		} ?: return false
		interrupts.clear(name) // this pass is the interrupt's destination
		objectives?.publish(
			name,
			ObjectiveKind.MANUAL,
			"Ordre manuel : ${queued.order.label()} ${queued.command.objectiveDetail()}".trimEnd(),
		)
		update(queued.id) { it.copy(state = ManualTaskState.RUNNING) }
		val startedAt = System.nanoTime()
		var outcome = "done"
		try {
			val result = run(name, queued.order, queued.command)
			if (result.waiting) {
				outcome = "waiting"
				update(queued.id) { it.copy(state = ManualTaskState.WAITING, detail = result.detail) }
				// The order stays pending, behind anything else queued: it retries
				// next pass and never blocks the lane.
				synchronized(lock) { pending.addLast(queued) }
				return false
			}
			update(queued.id) { it.copy(state = ManualTaskState.DONE, detail = result.detail, finishedAt = Instant.now()) }
		} catch (cancelled: CancellationException) {
			outcome = "cancelled"
			update(queued.id) { it.copy(state = ManualTaskState.FAILED, detail = "cancelled", finishedAt = Instant.now()) }
			throw cancelled
		} catch (interrupted: PassInterrupted) {
			outcome = "interrupted"
			update(queued.id) {
				it.copy(
					state = ManualTaskState.FAILED,
					detail = "interrupted: ${interrupted.reason.wire}",
					finishedAt = Instant.now(),
				)
			}
			throw interrupted
		} catch (failure: Exception) {
			// No retry policy: a failed manual order is reported and dropped; the job resumes.
			outcome = "failed"
			val cause = causeOf(failure)
			log.error("{}: manual {} order {} failed: {}", name, queued.order, queued.id, failure.message, failure)
			update(queued.id) {
				it.copy(state = ManualTaskState.FAILED, detail = cause, finishedAt = Instant.now())
			}
			// Shown instead of the idle fallback until the next activity starts.
			objectives?.publish(name, ObjectiveKind.ERROR, "Erreur : $cause")
		} finally {
			objectives?.clear(name, ObjectiveKind.MANUAL)
			metrics.manualOrder(queued.order.label(), outcome, (System.nanoTime() - startedAt).nanoseconds)
		}
		return true
	}

	/** Orders still waiting for a runner — a live queue depth for the gauges (roadmap #20). */
	fun pendingCount(): Int = synchronized(lock) { pending.size }

	/** Execute one order for [runner]; returns the report's summary or its wait. */
	private suspend fun run(runner: String, order: ManualOrder, command: ManualCommand): ManualRunOutcome {
		val character = gameApi.docs.characters.get(runner)
		pool.lockedBy(runner)?.let { pool.release(it.id) } // an interrupted chunk is unclaimed, not orphaned
		return when (order) {
			ManualOrder.GATHER -> ManualRunOutcome(fieldOrders.gather(character, command))
			ManualOrder.FIGHT -> ManualRunOutcome(fieldOrders.fight(character, command))
			ManualOrder.GROUP_UP -> ManualRunOutcome(fieldOrders.assemble(character, command))
			ManualOrder.GRIND -> ManualRunOutcome(fieldOrders.grind(character, command))
			ManualOrder.CRAFT -> fieldOrders.craft(character, command)
			ManualOrder.MERCHANT_SELL -> ManualRunOutcome(marketOrders.sell(character, command))
			ManualOrder.MERCHANT_BUY -> ManualRunOutcome(marketOrders.buy(character, command))
			ManualOrder.GRAND_EXCHANGE -> ManualRunOutcome(exchangeOrders.grandExchange(character, command))
			ManualOrder.BANK_USE -> ManualRunOutcome(marketOrders.bankItem(character, command, destroy = false))
			ManualOrder.BANK_DESTROY -> ManualRunOutcome(marketOrders.bankItem(character, command, destroy = true))
		}
	}

	/**
	 * The crew member that runs [order]: the explicit [ManualCommand.character]
	 * when the caller named one, else the role owning the activity.
	 */
	private suspend fun runnerFor(order: ManualOrder, command: ManualCommand): String {
		val owner = when (order) {
			ManualOrder.GATHER -> {
				val resource = costs.resourceDropping(checkNotNull(command.code))
					?: throw IllegalArgumentException("no resource gathers \"${command.code}\"")
				gathererFor(resource.skill)
			}

			ManualOrder.FIGHT, ManualOrder.GROUP_UP, ManualOrder.GRIND -> nameOf(CharacterRole.FIGHTER)

			ManualOrder.CRAFT -> {
				val code = checkNotNull(command.code)
				val item = try {
					gameApi.docs.items.get(code)
				} catch (unknown: GameApiException) {
					throw IllegalArgumentException("unknown item \"$code\"")
				}
				val skill = item.craft?.skill
					?: throw IllegalArgumentException("\"$code\" has no recipe to craft")
				when (skill) {
					CraftSkill.ALCHEMY, CraftSkill.COOKING -> nameOf(CharacterRole.ALCHEMIST_COOK)
					else -> nameOf(CharacterRole.CRAFTER)
				}
			}

			ManualOrder.MERCHANT_SELL, ManualOrder.MERCHANT_BUY, ManualOrder.GRAND_EXCHANGE ->
				nameOf(CharacterRole.ALCHEMIST_COOK)

			ManualOrder.BANK_USE, ManualOrder.BANK_DESTROY -> nameOf(CharacterRole.ALCHEMIST_COOK)
		}
		val override = command.character ?: return owner
		require(CharacterRoster.byName(override) != null) {
			"unknown character \"$override\" (the roster is ${CharacterRoster.all.joinToString { it.name }})"
		}
		return override
	}

	/** Append one report, keeping the newest [HISTORY] only. Call under [lock]. */
	private fun record(report: ManualTaskReport) {
		reports.add(report)
		while (reports.size > HISTORY) reports.removeAt(0)
	}

	/** Patch the report [id] in place. */
	private fun update(id: Long, change: (ManualTaskReport) -> ManualTaskReport) = synchronized(lock) {
		val index = reports.indexOfLast { it.id == id }
		if (index >= 0) reports[index] = change(reports[index])
		Unit
	}

	companion object {
		/** The interrupt reason a queued order carries (consumed by the timegate). */
		val INTERRUPT_REASON = InterruptReason.MANUAL_ORDER

		/** Queued/finished orders the report keeps. */
		const val HISTORY = 50

		/** How long a `wait=true` report request waits for an order to end by default. */
		val WAIT_TIMEOUT: Duration = 60.seconds

		/** Poll interval while waiting for an order to end. */
		private val WAIT_POLL: Duration = 250.milliseconds

		private val log = LoggerFactory.getLogger(ManualTaskService::class.java)

		/** The roster member owning [skill]'s gathering; fishing has no role, the alchemist runs it. */
		internal fun gathererFor(skill: GatheringSkill): String = when (skill) {
			GatheringSkill.MINING -> nameOf(CharacterRole.MINER)
			GatheringSkill.WOODCUTTING -> nameOf(CharacterRole.WOODWORKER)
			GatheringSkill.ALCHEMY, GatheringSkill.FISHING -> nameOf(CharacterRole.ALCHEMIST_COOK)
		}

		private fun nameOf(role: CharacterRole): String =
			checkNotNull(CharacterRoster.byRole(role)) { "the roster has no $role" }.name
	}
}
