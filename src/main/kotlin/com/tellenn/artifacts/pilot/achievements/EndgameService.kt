package com.tellenn.artifacts.pilot.achievements

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.engine.CharacterManager
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.engine.PassKind
import com.tellenn.artifacts.engine.PassLane
import com.tellenn.artifacts.engine.PassObjective
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The end game (roadmap #15): once the crafter reaches the server's max
 * character level, the crew's default action becomes clearing the account's
 * achievements.
 *
 * Per pass, when the end game is on:
 *  - the **crafter keeps his own job** (high-end crafting for the crew and the
 *    bosses stays his priority);
 *  - **material work for the crafter pre-empts achievements** for the
 *    character it was queued to: the normal job pass runs and serves the chunk
 *    (the bus interrupt already points there);
 *  - everyone else works one claimed achievement objective;
 *  - **when every achievement is complete**, the crew is notified (log) and
 *    stopped ([CharacterManager.stopAll]).
 *
 * This is an engine-level priority step like the raid or group-up passes, not
 * a job: it runs before the character's job in
 * [com.tellenn.artifacts.engine.JobEngine] and returns true when it owned the
 * pass.
 */
@Service
class EndgameService(
	private val gameApi: GameApi,
	private val tracker: AchievementTracker,
	private val planner: AchievementPlanner,
	private val worker: AchievementWorker,
	private val bus: InterCharacterBus,
	private val manager: CharacterManager,
) : PassLane {

	private val log = LoggerFactory.getLogger(EndgameService::class.java)

	override val kind: PassKind = PassKind.ENDGAME

	/** Published by the engine while an endgame step runs; the endgame lane reports nothing itself. */
	override val label: String? = "Je vise la fin de partie"

	/** The server's cap, fetched once; tests override it instead of calling the API. */
	internal var maxLevelOverride: Int? = null

	/** How long a character with no plannable objective idles before checking again. */
	internal var idleDelay: Duration = 15.seconds

	private var serverMaxLevel: Int? = null

	/** Once every achievement is cleared the crew stays stopped. */
	private val stopped = AtomicBoolean(false)

	/** One endgame step for [name]; true when the step owned the pass (work done, idling or completion). */
	override suspend fun step(name: String, objective: PassObjective): Boolean {
		if (stopped.get()) throw CancellationException("every achievement is complete")
		val definition = CharacterRoster.byName(name) ?: return false
		val character = gameApi.docs.characters.get(name)
		val crafter = if (definition.role == CharacterRole.CRAFTER) {
			character
		} else {
			gameApi.docs.characters.get(CharacterRoster.byRole(CharacterRole.CRAFTER)?.name ?: return false)
		}
		if (crafter.level < maxLevel()) return false
		if (definition.role == CharacterRole.CRAFTER) return false
		if (bus.hasWork(name)) return false

		if (tracker.allComplete(character)) {
			stopped.set(true)
			log.info("Every achievement is complete — stopping the crew.")
			manager.stopAll()
			throw CancellationException("every achievement is complete")
		}

		val work = planner.plan(character, definition.role)
		if (work == null) {
			log.info("{} ({}) has no achievement objective it can advance yet — idling.", name, definition.role)
			delay(idleDelay)
			return true
		}
		return try {
			worker.work(character, work.step)
			tracker.invalidate()
			true
		} finally {
			planner.release(work, name)
		}
	}

	/** The server's max character level, cached; 50 when the status read fails. */
	private suspend fun maxLevel(): Int {
		maxLevelOverride?.let { return it }
		serverMaxLevel?.let { return it }
		val fetched = runCatching { gameApi.docs.meta.server().maxLevel }.getOrDefault(FALLBACK_MAX_LEVEL)
		serverMaxLevel = fetched
		return fetched
	}

	companion object {
		/** Used only when the server status cannot be read. */
		internal const val FALLBACK_MAX_LEVEL = 50
	}
}
