package com.tellenn.artifacts.engine

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.boot.BootRoutine
import com.tellenn.artifacts.pilot.CharacterInitializer
import com.tellenn.artifacts.pilot.jobs.JobInitializer
import com.tellenn.artifacts.realtime.WorldListener
import com.tellenn.artifacts.world.WorldGraphProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Engine lifecycle components. Plain services (`CharacterInitializer`,
 * `JobInitializer`, `MovementService`, …) are component-scanned via `@Service`;
 * only beans needing special lifecycle handling get factory methods here.
 */
@Configuration
class EngineConfiguration {

	/** Per-character loop lifecycle manager; `close()` is the bean destroy method. */
	@Bean(destroyMethod = "close")
	fun characterManager(): CharacterManager = CharacterManager()

	/**
	 * The start-up routine (roadmap #1). Assembled only when explicitly
	 * enabled (`artifa.boot.run-on-startup`, true in the production yaml): the
	 * test context boots with no game token and no Mongo, and must not fire
	 * the boot sequence.
	 */
	@Bean(destroyMethod = "close")
	@ConditionalOnProperty("artifa.boot.run-on-startup", havingValue = "true")
	fun bootRoutine(
		gameApi: GameApi,
		world: WorldGraphProvider,
		roster: CharacterInitializer,
		jobs: JobInitializer,
		engine: JobEngine,
		listener: WorldListener,
	): BootRoutine = BootRoutine(gameApi, world, roster, jobs, engine, listener)
}
