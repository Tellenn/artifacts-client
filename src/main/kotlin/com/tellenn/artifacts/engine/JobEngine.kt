package com.tellenn.artifacts.engine

import com.tellenn.artifacts.pilot.CharacterDefinition
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.pilot.GeTaskService
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.pilot.MerchantTaskService
import com.tellenn.artifacts.pilot.RaidService
import com.tellenn.artifacts.pilot.WorldEventPriority
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.pilot.jobs.CharacterJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Bridges jobs to loops: for every roster character whose role has a
 * [CharacterJob], registers and starts a loop on the [CharacterManager];
 * characters without a job (fighter, crafter — delayed) stay idle, logged.
 *
 * The loop body runs the job's passes back-to-back. A failed pass logs and
 * is retried after [retryDelay] — the same forever-policy as the boot
 * routine: a game hiccup never kills a character's loop for good, and a
 * fresh pass loses nothing (the game server is the persistence layer).
 * Cancellation (engine stop, app shutdown) is the only way out.
 */
@Service
class JobEngine(
	private val manager: CharacterManager,
	jobs: List<CharacterJob>,
	private val geTasks: GeTaskService? = null,
	private val merchantTasks: MerchantTaskService? = null,
	private val raid: RaidService? = null,
	private val groupUp: GroupUpService? = null,
	private val worldEvents: WorldEventPriority? = null,
) {

	/**
	 * Wait between failed passes — the 10-minute policy, matching the boot
	 * routine. A var only so tests can shorten it.
	 */
	internal var retryDelay: Duration = 10.minutes

	private val jobsByRole: Map<CharacterRole, CharacterJob> = jobs.associateBy { it.role }

	/** Register and start a loop per roster character whose role has a job; the rest stay idle, logged. */
	fun startAll() {
		for (definition in CharacterRoster.all) {
			val job = jobsByRole[definition.role]
			if (job == null) {
				log.info("{} ({}) has no job yet — staying idle.", definition.name, definition.role)
				continue
			}
			manager.start(definition.name) { loop(definition, job) }
			log.info("{} ({}) loop started.", definition.name, definition.role)
		}
	}

	/** The loop body: one character's passes, back-to-back, with the retry policy. */
	internal suspend fun loop(definition: CharacterDefinition, job: CharacterJob) {
		var attempt = 1
		while (true) {
			try {
				// Priority: Manual (queued GE / merchant tasks, #10-#12) → raid → world event → group-up → the job.
				// A raid is a committed weekly plan, so it outranks ad-hoc events.
				if (geTasks?.step(definition.name) == true) {
					attempt = 1
					continue
				}
				if (merchantTasks?.step(definition.name) == true) {
					attempt = 1
					continue
				}
				if (raid?.step(definition.name) == true) {
					attempt = 1
					continue
				}
				if (worldEvents?.step(definition.name) == true) {
					attempt = 1
					continue
				}
				// A live group-up makes this pass a group-up step, not the job's.
				if (groupUp?.step(definition.name) == true) {
					attempt = 1
					continue
				}
				job.pass(definition.name)
				attempt = 1
			} catch (interrupted: PassInterrupted) {
				// Not a failure: the next pass runs the interrupting activity.
				log.info(
					"{} ({}): pass interrupted ({}) — starting the next pass.",
					definition.name, definition.role, interrupted.reason,
				)
				attempt = 1
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				log.warn(
					"{} ({}): pass {} failed: {} — retrying in {}.",
					definition.name, definition.role, attempt, failure.message, retryDelay,
				)
				delay(retryDelay)
				attempt += 1
			}
		}
	}

	companion object {
		private val log = LoggerFactory.getLogger(JobEngine::class.java)
	}
}
