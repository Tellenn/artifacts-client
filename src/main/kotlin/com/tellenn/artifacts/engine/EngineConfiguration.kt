package com.tellenn.artifacts.engine

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.pilot.CharacterInitializer
import com.tellenn.artifacts.pilot.jobs.JobInitializer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Engine components: per-character loop lifecycle and roster setup. */
@Configuration
class EngineConfiguration {

	/** Per-character loop lifecycle manager; `close()` is the bean destroy method. */
	@Bean
	fun characterManager(): CharacterManager = CharacterManager()

	/** Creates missing roster characters at start-up; called by the boot routine. */
	@Bean
	fun characterInitializer(gameApi: GameApi): CharacterInitializer = CharacterInitializer(gameApi)

	/** Shared start-of-job routine: bank trip and full deposit before any job activity. */
	@Bean
	fun jobInitializer(gameApi: GameApi): JobInitializer = JobInitializer(gameApi)
}
