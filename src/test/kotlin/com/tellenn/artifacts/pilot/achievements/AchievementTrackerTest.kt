package com.tellenn.artifacts.pilot.achievements

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.achievement.AccountAchievement
import com.tellenn.artifacts.api.model.achievement.AccountAchievementObjective
import com.tellenn.artifacts.api.model.achievement.AchievementRewards
import com.tellenn.artifacts.api.model.achievement.AchievementType
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AchievementTrackerTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val character = sampleCharacter(name = "Renoir")

	/** A controllable clock so the TTL is asserted without waiting. */
	private class TestClock(var now: Instant = Instant.parse("2026-12-09T00:00:00Z")) : Clock() {
		override fun getZone(): ZoneId = ZoneOffset.UTC
		override fun withZone(zone: ZoneId): Clock = this
		override fun instant(): Instant = now
	}

	private fun achievement(
		code: String,
		vararg objectives: AccountAchievementObjective,
		completedAt: String? = null,
	) = AccountAchievement(
		name = code,
		code = code,
		description = "test",
		points = 1,
		objectives = objectives.toList(),
		rewards = AchievementRewards(),
		completedAt = completedAt,
	)

	private fun objective(type: AchievementType, target: String?, progress: Int, total: Int) =
		AccountAchievementObjective(type = type, target = target, progress = progress, total = total)

	/** A game API whose account-achievements read answers [achievements]; counts the calls. */
	private fun api(achievements: List<AccountAchievement>, calls: AtomicInteger): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			check(path == "accounts/tellenn/achievements") { "unexpected path: $path" }
			calls.incrementAndGet()
			respond(
				json.encodeToString(
					DataPage.serializer(AccountAchievement.serializer()),
					DataPage(achievements, achievements.size, 1, achievements.size, 1),
				),
			)
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	@Test
	fun `remaining flattens only the open objectives of incomplete achievements`() = runTest {
		val tracker = AchievementTracker(
			api(
				listOf(
					achievement(
						"done",
						objective(AchievementType.GATHERING, "maple_wood", 10, 10),
						completedAt = "2026-12-08T00:00:00Z",
					),
					achievement(
						"open",
						objective(AchievementType.GATHERING, "maple_wood", 5, 10),
						objective(AchievementType.CRAFTING, "iron_bar", 10, 10),
					),
				),
				AtomicInteger(),
			),
		)

		val remaining = tracker.remaining(character)

		assertEquals(1, remaining.size)
		assertEquals("maple_wood", remaining.single().target)
		assertEquals(5, remaining.single().remaining)
	}

	@Test
	fun `the account read is cached until it expires or is invalidated`() = runTest {
		val calls = AtomicInteger()
		val clock = TestClock()
		val tracker = AchievementTracker(
			api(listOf(achievement("a", objective(AchievementType.TASK, null, 0, 3))), calls),
		)
		tracker.clock = clock

		tracker.remaining(character)
		tracker.remaining(character)
		assertEquals(1, calls.get(), "a second read inside the TTL must not hit the API")

		clock.now = clock.now.plusSeconds(61)
		tracker.remaining(character)
		assertEquals(2, calls.get(), "an expired read is fetched again")

		tracker.invalidate()
		tracker.remaining(character)
		assertEquals(3, calls.get(), "invalidate forces the next read")
	}

	@Test
	fun `allComplete trusts a real read but not an empty one`() = runTest {
		val complete = AchievementTracker(
			api(listOf(achievement("a", objective(AchievementType.TASK, null, 3, 3))), AtomicInteger()),
		)
		assertTrue(complete.allComplete(character))

		val empty = AchievementTracker(api(emptyList(), AtomicInteger()))
		assertFalse(empty.allComplete(character), "an empty answer is a bad read, not a finished account")

		val open = AchievementTracker(
			api(listOf(achievement("a", objective(AchievementType.TASK, null, 1, 3))), AtomicInteger()),
		)
		assertFalse(open.allComplete(character))
	}
}
