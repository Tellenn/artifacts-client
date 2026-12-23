package com.tellenn.artifacts.engine

import com.tellenn.artifacts.pilot.CharacterDefinition
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.pilot.ManualTaskService
import com.tellenn.artifacts.pilot.RaidService
import com.tellenn.artifacts.pilot.WorldEventPriority
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.api.remainingCooldown
import com.tellenn.artifacts.command.causeOf
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import com.tellenn.artifacts.pilot.ObjectiveKind
import com.tellenn.artifacts.pilot.ObjectiveTracker
import com.tellenn.artifacts.pilot.jobs.CharacterJob
import com.tellenn.artifacts.pilot.jobs.PassObjective
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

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
	private val manualTasks: ManualTaskService? = null,
	private val raid: RaidService? = null,
	private val groupUp: GroupUpService? = null,
	private val worldEvents: WorldEventPriority? = null,
	private val endgame: com.tellenn.artifacts.pilot.achievements.EndgameService? = null,
	private val metrics: ArtifactsClientMetrics = ArtifactsClientMetrics.NONE,
	private val objectives: ObjectiveTracker? = null,
) {

	/**
	 * Wait between failed passes — the 10-minute policy, matching the boot
	 * routine. A var only so tests can shorten it.
	 */
	internal var retryDelay: Duration = 10.minutes

	/**
	 * How many consecutive interrupts for the same reason are free before
	 * backing off. An interrupt is normally not a failure (the next pass runs
	 * the interrupting activity), but the same one repeating means no pass
	 * makes progress: the wait then doubles from [interruptBackoff] up to
	 * [interruptBackoffMax]. Any progress resets the streak.
	 */
	internal var interruptGrace: Int = 2

	/** First wait of a repeated interrupt, doubled per extra occurrence. */
	internal var interruptBackoff: Duration = 2.seconds

	/** Ceiling of the repeated-interrupt wait. */
	internal var interruptBackoffMax: Duration = 1.minutes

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
		// Consecutive interrupts for the same reason, and which reason: the same
		// one repeating means no pass makes progress (a material request nobody
		// can serve), so the loop backs off instead of spinning on the API.
		var interruptStreak = 0
		var lastInterrupt: String? = null
		// A pass that did something ends the interrupt streak: the next one is new work.
		fun progressed() {
			attempt = 1
			interruptStreak = 0
			lastInterrupt = null
		}
		while (true) {
			try {
				// Priority: Manual (queued GE / merchant / gather-fight-grind orders, #10-#12) → raid → world event → group-up → the job.
				// A raid is a committed weekly plan, so it outranks ad-hoc events.
				if (timedStep(definition, "manual") { manualTasks?.step(definition.name) == true }) {
					progressed()
					continue
				}
				if (timedStep(definition, "raid") { raid?.step(definition.name) == true }) {
					progressed()
					continue
				}
				if (timedStep(definition, "event") { worldEvents?.step(definition.name) == true }) {
					progressed()
					continue
				}
				// A live group-up makes this pass a group-up step, not the job's.
				if (timedStep(definition, "group_up") {
						tracked(definition, "Je rassemble l'équipe") { groupUp?.step(definition.name) == true }
					}
				) {
					progressed()
					continue
				}
				// At max level the endgame owns the pass: achievements for everyone
				// but the crafter (whose own job keeps crafting). Material work for
				// the crafter was checked there and falls through to the job.
				if (timedStep(definition, "endgame") {
						tracked(definition, "Je vise la fin de partie") { endgame?.step(definition.name) == true }
					}
				) {
					progressed()
					continue
				}
				timedStep(definition, "job") {
					tracked(definition, job.passLabel) { objective ->
						job.pass(definition.name, objective)
						true
					}
				}
				progressed()
			} catch (interrupted: PassInterrupted) {
				// Not a failure: the next pass runs the interrupting activity. But
				// when the same interrupt repeats, the next pass is stuck on it too:
				// back off so an unservable request cannot spin the API all hour.
				interruptStreak = if (interrupted.reason == lastInterrupt) interruptStreak + 1 else 1
				lastInterrupt = interrupted.reason
				val wait = interruptWait(interruptStreak)
				if (wait > Duration.ZERO) {
					log.info(
						"{} ({}): pass interrupted ({}) {} times in a row with no progress, waiting {} before the next pass.",
						definition.name, definition.role, interrupted.reason, interruptStreak, wait,
					)
					delay(wait)
				} else {
					log.info(
						"{} ({}): pass interrupted ({}) — starting the next pass.",
						definition.name, definition.role, interrupted.reason,
					)
				}
				attempt = 1
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				interruptStreak = 0
				lastInterrupt = null
				val wait = retryWait(failure)
				// The front shows the precise cause instead of the idle fallback
				// during the retry wait; the next pass's own label drops it.
				objectives?.publish(definition.name, ObjectiveKind.ERROR, "Erreur : ${causeOf(failure)}")
				log.warn(
					"{} ({}): pass {} failed: {} — retrying in {}.",
					definition.name, definition.role, attempt, failure.message, wait,
				)
				delay(wait)
				attempt += 1
			}
		}
	}

	/** The wait before retrying the [streak]-th consecutive identical interrupt. */
	private fun interruptWait(streak: Int): Duration {
		val over = streak - interruptGrace
		if (over <= 0) return Duration.ZERO
		val factor = 1L shl (over - 1).coerceAtMost(20)
		val millis = (interruptBackoff.inWholeMilliseconds * factor)
			.coerceAtMost(interruptBackoffMax.inWholeMilliseconds)
		return millis.milliseconds
	}

	/**
	 * How long to wait before retrying a failed pass: a 499 states its pending
	 * cooldown, so wait exactly that (plus a second of slack) instead of the
	 * blind [retryDelay]; anything else keeps the 10-minute policy.
	 */
	private fun retryWait(failure: Exception): Duration =
		(failure as? GameApiException)?.remainingCooldown()
			?.let { it.toMillis().milliseconds + 1.seconds }
			?: retryDelay

	/**
	 * Runs one pass step and records its duration under [kind] (roadmap #20):
	 * the outcome is the step's own ending, so a failure never inherits the
	 * label of the step that was never reached.
	 */
	private suspend fun timedStep(definition: CharacterDefinition, kind: String, block: suspend () -> Boolean): Boolean {
		val startedAt = System.nanoTime()
		var outcome = "done"
		try {
			return block()
		} catch (interrupted: PassInterrupted) {
			outcome = "interrupted"
			throw interrupted
		} catch (cancelled: CancellationException) {
			outcome = "cancelled"
			throw cancelled
		} catch (failure: Exception) {
			outcome = "failed"
			throw failure
		} finally {
			metrics.pass(definition.name, kind, outcome, (System.nanoTime() - startedAt).nanoseconds)
		}
	}

	/**
	 * Runs one pass step under the character's objective label (roadmap #23):
	 * the step starts on [label] and may replace it through the [PassObjective]
	 * it receives; the label is cleared afterwards, so a stale objective never
	 * lingers past its pass.
	 */
	private suspend fun tracked(
		definition: CharacterDefinition,
		label: String,
		block: suspend (PassObjective) -> Boolean,
	): Boolean {
		val objective = PassObjective { said ->
			objectives?.publish(definition.name, ObjectiveKind.JOB, said)
		}
		objective.say(label)
		try {
			return block(objective)
		} finally {
			objectives?.clear(definition.name, ObjectiveKind.JOB)
		}
	}

	companion object {
		private val log = LoggerFactory.getLogger(JobEngine::class.java)
	}
}
