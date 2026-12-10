package com.tellenn.artifacts.boot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.engine.JobEngine
import com.tellenn.artifacts.pilot.CharacterInitializer
import com.tellenn.artifacts.pilot.RaidService
import com.tellenn.artifacts.pilot.jobs.JobInitializer
import com.tellenn.artifacts.realtime.WorldListener
import com.tellenn.artifacts.world.WorldGraphProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * The start-up routine (roadmap #1): runs once on application boot, off the
 * main thread, and brings the whole crew to a known state:
 *
 *  1. **clock alignment + token validation** — one free `GET /` (its
 *     `server_time` aligns the process clock, roadmap #13) and one cheap
 *     authenticated read (`GET /my/rates`);
 *  2. **world sync** — [WorldGraphProvider.refresh], eagerly at boot so every
 *     later `travelTo` plans over a fresh, persisted graph;
 *  3. **roster** — [CharacterInitializer.ensureRoster], idempotent;
 *  4. **normalize** — [JobInitializer.initializeAll] in parallel: every
 *     character fetches its data, walks to the nearest bank and deposits
 *     everything, ending in a clean, known state;
 *  5. **loops** — [JobEngine.startAll]: one control loop per roster
 *     character whose role has a job (the fighter and crafter stay idle
 *     until their activities are defined).
 *  6. **raid scheduler** — [RaidService.start]: the weekly raid timer (#9),
 *     best-effort like the listener (it retries on its own).
 *  7. **world listener** — best-effort realtime start; a listener failure must
 *     never fail or retry the boot sequence.
 *
 * Decisions (see docs/roadmap.md #1):
 *  - **Fresh start each boot.** The game server is the persistence layer
 *    (position, inventory, bank, cooldowns live upstream), and step 4 already
 *    normalizes state — a restart only loses loop *intent*, which has no
 *    representation yet. Resume is a follow-up once jobs have multi-boot goals.
 *  - **Retry forever, every 10 minutes.** Any failed pass logs, waits
 *    [retryDelay] and re-runs the whole sequence. Every step is idempotent, so
 *    re-running from the top is safe; the app stays up while the game (or
 *    Mongo) is down, and boot never crashes the process.
 */
class BootRoutine(
	private val gameApi: GameApi,
	private val world: WorldGraphProvider,
	private val catalog: CatalogCache,
	private val roster: CharacterInitializer,
	private val jobs: JobInitializer,
	private val engine: JobEngine,
	private val raids: RaidService,
	private val worldListener: WorldListener,
	private val retryDelay: Duration = 10.minutes,
) : ApplicationRunner, AutoCloseable {

	private val log = LoggerFactory.getLogger(BootRoutine::class.java)

	private val scope = CoroutineScope(
		SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, throwable ->
			log.error("Start-up routine crashed outside the retry loop: {}", throwable.message, throwable)
		},
	)

	/** [ApplicationRunner] entry point: launches [awaitBoot] off the main thread. */
	override fun run(args: ApplicationArguments) {
		scope.launch { awaitBoot() }
	}

	/** The boot sequence, one pass. Every step is idempotent — a retry just re-runs it. */
	suspend fun boot() {
		gameApi.docs.meta.server()
		gameApi.docs.account.rates()
		log.info("Token accepted; syncing the item, monster, resource and NPC catalogs from the game…")
		catalog.replace(
			gameApi.docs.items.fetchAll(),
			gameApi.docs.monsters.fetchAll(),
			gameApi.docs.resources.fetchAll(),
			gameApi.docs.npcs.fetchAll(),
			gameApi.docs.npcs.fetchAllItems(),
		)
		log.info("Catalogs synced; syncing the world graph from the game…")
		world.refresh()
		log.info("World graph synced; ensuring the roster exists…")
		roster.ensureRoster()
		log.info("Roster ensured; bank-normalizing every character…")
		jobs.initializeAll()
		log.info("Crew normalized; starting the character loops…")
		engine.startAll()
		raids.start()
		try {
			worldListener.start()
		} catch (failure: Exception) {
			log.warn("World listener could not be started; continuing without it.", failure)
		}
	}

	/**
	 * Runs [boot] until it completes. A failed pass — API unreachable, token
	 * rejected, Mongo down — logs, waits [retryDelay] and retries the whole
	 * sequence, forever; a rejected token (401/403) additionally says so. The
	 * only way out is completion or cancellation (app shutdown).
	 */
	suspend fun awaitBoot() {
		var attempt = 1
		while (scope.isActive) {
			try {
				boot()
				log.info("Start-up complete after {} attempt(s).", attempt)
				return
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				log.warn(
					"Start-up attempt {} failed: {} — retrying in {}.",
					attempt, failure.message, retryDelay,
				)
				if (failure is GameApiException && (failure.statusCode == 401 || failure.statusCode == 403)) {
					log.error(
						"The game rejected our token ({}). Fix ARTIFACTS_API_TOKEN and restart the app.",
						failure.statusCode,
					)
				}
				delay(retryDelay)
				attempt += 1
			}
		}
	}

	/** Shuts the routine down (application stop). */
	override fun close() = scope.cancel(CancellationException("Boot routine stopped"))
}
