package com.tellenn.artifacts.pilot.achievements

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.achievement.AchievementType
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.engine.CharacterManager
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EndgameServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val kepo = sampleCharacter(name = "Kepo")
	private val crafter = sampleCharacter(name = "Renoir")

	private val tracker = mock(AchievementTracker::class.java)
	private val planner = mock(AchievementPlanner::class.java)
	private val worker = mock(AchievementWorker::class.java)
	private val bus = mock(InterCharacterBus::class.java)
	private val manager = mock(CharacterManager::class.java)

	/** A game API serving character reads; the roster's five names map to [characters]. */
	private fun api(characters: Map<String, Character>): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			check(path.startsWith("characters/")) { "unexpected path: $path" }
			val name = path.removePrefix("characters/")
			respond(
				json.encodeToString(
					GameEnvelope.serializer(Character.serializer()),
					GameEnvelope(characters.getValue(name)),
				),
			)
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	private fun endgame(crafterLevel: Int): EndgameService {
		val characters = mapOf(
			"Kepo" to kepo,
			"Renoir" to crafter.copy(level = crafterLevel),
			"Cloud" to sampleCharacter(name = "Cloud"),
			"Aerith" to sampleCharacter(name = "Aerith"),
			"Tellenn" to sampleCharacter(name = "Tellenn"),
		)
		return EndgameService(api(characters), tracker, planner, worker, bus, manager).also {
			it.maxLevelOverride = 50
		}
	}

	private fun work(step: AchievementStep = AchievementStep.Task) = AchievementWork(
		objective = AchievementObjectiveProgress(
			achievementCode = "a",
			achievementName = "a",
			type = AchievementType.TASK,
			target = null,
			progress = 0,
			total = 3,
		),
		step = step,
	)

	@Test
	fun `below the crafter's max level the endgame leaves the pass to the job`() = runTest {
		val endgame = endgame(crafterLevel = 49)

		assertFalse(endgame.step("Kepo"))

		verifyNoInteractions(planner, worker, manager)
	}

	@Test
	fun `at max level a non-crafter works a planned objective`() = runTest {
		val endgame = endgame(crafterLevel = 50)
		val planned = work()
		doReturn(false).`when`(tracker).allComplete(kepo, false)
		doReturn(planned).`when`(planner).plan(kepo, CharacterRole.WOODWORKER)

		assertTrue(endgame.step("Kepo"))

		verify(worker).work(kepo, AchievementStep.Task)
		verify(tracker).invalidate()
		verify(planner).release(planned, "Kepo")
	}

	@Test
	fun `the crafter keeps his own job at max level`() = runTest {
		val endgame = endgame(crafterLevel = 50)

		assertFalse(endgame.step("Renoir"))

		verifyNoInteractions(planner, worker)
	}

	@Test
	fun `material work queued for the crafter pre-empts achievements`() = runTest {
		val endgame = endgame(crafterLevel = 50)
		doReturn(true).`when`(bus).hasWorkFor("Kepo")

		assertFalse(endgame.step("Kepo"))

		verify(planner, never()).plan(kepo, CharacterRole.WOODWORKER)
	}

	@Test
	fun `an objective nobody can plan yet idles the character instead of running its old job`() = runTest {
		val endgame = endgame(crafterLevel = 50)
		doReturn(false).`when`(tracker).allComplete(kepo, false)
		doReturn(null).`when`(planner).plan(kepo, CharacterRole.WOODWORKER)

		assertTrue(endgame.step("Kepo"))

		assertEquals(15_000L, currentTime, "the character idles one delay, not a hot loop")
	}

	@Test
	fun `every achievement complete notifies and stops the crew`() = runTest {
		val endgame = endgame(crafterLevel = 50)
		doReturn(true).`when`(tracker).allComplete(kepo, false)

		assertFailsWith<CancellationException> { endgame.step("Kepo") }

		verify(manager).stopAll()
		verify(planner, never()).plan(kepo, CharacterRole.WOODWORKER)
	}
}
