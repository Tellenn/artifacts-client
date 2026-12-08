package com.tellenn.artifacts

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the deployment config to Spring Boot's real property names.
 *
 * Boot 4 binds Mongo under `spring.mongodb.*` (Boot 3 used
 * `spring.data.mongodb.*`): a compose file with the old names boots against
 * `mongodb://localhost/test` instead of the deployed database, silently.
 * See docs/bugs.md.
 */
class DeploymentConfigTest {

	@Test
	fun `docker compose uses the Spring Boot 4 mongo property names`() {
		val compose = File("docker-compose.yml").readText()

		assertTrue(compose.contains("SPRING_MONGODB_URI"), "compose must set SPRING_MONGODB_URI")
		assertTrue(compose.contains("SPRING_MONGODB_DATABASE"), "compose must set SPRING_MONGODB_DATABASE")
		assertFalse(
			compose.contains("SPRING_DATA_MONGODB"),
			"Boot 4 no longer binds spring.data.mongodb.* — the old env names are dead",
		)
	}
}
