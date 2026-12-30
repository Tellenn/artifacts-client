package com.tellenn.artifacts.engine

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.boot.BootRoutine
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import com.tellenn.artifacts.pilot.CharacterInitializer
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.pilot.ManualTaskService
import com.tellenn.artifacts.pilot.RaidService
import com.tellenn.artifacts.pilot.WorldEventPriority
import com.tellenn.artifacts.pilot.achievements.EndgameService
import com.tellenn.artifacts.pilot.jobs.JobInitializer
import com.tellenn.artifacts.realtime.WorldListener
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CombatService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.world.WorldGraphProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Engine lifecycle components. Plain services (`CharacterInitializer`,
 * `JobInitializer`, `MovementService`, …) are component-scanned via `@Service`;
 * only beans needing special lifecycle handling — or, for [jobEngine], an
 * explicit lane order — get factory methods here.
 */
@Configuration
class EngineConfiguration {

	/** Per-character loop lifecycle manager; `close()` is the bean destroy method. */
	@Bean(destroyMethod = "close")
	fun characterManager(): CharacterManager = CharacterManager()

	/**
	 * The character loop engine. The lane list IS the pass priority — manual
	 * orders (queued GE / merchant / gather-fight-grind, #10-#12) first, then
	 * raids (a committed weekly plan outranks ad-hoc events), world events,
	 * group-ups, the endgame, and finally the character's own job, which the
	 * engine appends as the ladder's floor. Insert, remove or re-rank a lane
	 * here, never in the engine.
	 */
	@Bean
	fun jobEngine(
		manager: CharacterManager,
		manual: ManualTaskService,
		raids: RaidService,
		worldEvents: WorldEventPriority,
		groupUp: GroupUpService,
		endgame: EndgameService,
		jobs: List<CharacterJob>,
		metrics: ArtifactsClientMetrics,
		objectives: ObjectiveTracker,
	): JobEngine = JobEngine(
		manager,
		listOf(manual, raids, worldEvents, groupUp, endgame),
		jobs,
		metrics,
		objectives,
	)

	/**
	 * The raid scheduler (roadmap #9): lifecycle-owned, started by the boot
	 * routine after the character loops; `close()` stops its coroutines.
	 */
	@Bean(destroyMethod = "close")
	fun raidService(
		gameApi: GameApi,
		movement: MovementService,
		gear: TaskGearService,
		combat: CombatService,
		bank: BankService,
		equipment: EquipmentService,
		interrupts: InterruptFlag,
		objectives: ObjectiveTracker,
	): RaidService = RaidService(gameApi, movement, gear, combat, bank, equipment, interrupts, objectives)

	/**
	 * The start-up routine (roadmap #1). Assembled only when explicitly
	 * enabled (`artifacts-client.boot.run-on-startup`, true in the production yaml): the
	 * test context boots with no game token and no Mongo, and must not fire
	 * the boot sequence.
	 */
	@Bean(destroyMethod = "close")
	@ConditionalOnProperty("artifacts-client.boot.run-on-startup", havingValue = "true")
	fun bootRoutine(
		gameApi: GameApi,
		world: WorldGraphProvider,
		catalog: CatalogCache,
		roster: CharacterInitializer,
		jobs: JobInitializer,
		engine: JobEngine,
		raids: RaidService,
		listener: WorldListener,
	) : BootRoutine = BootRoutine(gameApi, world, catalog, roster, jobs, engine, raids, listener)
}