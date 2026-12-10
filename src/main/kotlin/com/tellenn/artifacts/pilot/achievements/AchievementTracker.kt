package com.tellenn.artifacts.pilot.achievements

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.achievement.AccountAchievement
import com.tellenn.artifacts.api.model.achievement.AchievementType
import com.tellenn.artifacts.api.model.character.Character
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * One still-open objective of the account's achievement list, flattened from
 * its achievement: what to do ([type], [target]) and how far it already got
 * ([progress] of [total]). Account progress is shared, so any character's
 * work advances it.
 */
data class AchievementObjectiveProgress(
	val achievementCode: String,
	val achievementName: String,
	val type: AchievementType,
	val target: String?,
	val progress: Int,
	val total: Int,
) {
	/** How much is still missing on this objective. */
	val remaining: Int get() = (total - progress).coerceAtLeast(0)

	/** Stable identity of the objective, for in-flight claims. */
	val key: String get() = "$achievementCode:${type.name}:${target.orEmpty()}:$total"
}

/**
 * Reads the account's achievements with their live progress
 * (`GET /accounts/{account}/achievements`), TTL-cached: progress only moves
 * when the crew acts, and every pass does not need a fresh read of all 91
 * achievements. [invalidate] is called after a step that may have moved one.
 *
 * The account comes from the character snapshot itself ([Character.account]),
 * so no extra identity call is needed.
 */
@Service
class AchievementTracker(private val gameApi: GameApi) {

	/** Overridable clock, for tests of the TTL. */
	internal var clock: Clock = Clock.systemUTC()

	/** How long a read is reused; progress is refreshed after every worked step anyway. */
	internal var ttl: Duration = Duration.ofSeconds(60)

	private data class Cached(val account: String, val at: Instant, val achievements: List<AccountAchievement>)

	@Volatile
	private var cache: Cached? = null

	/** The account's full achievement list, from the cache unless stale or [force]d. */
	suspend fun achievements(character: Character, force: Boolean = false): List<AccountAchievement> {
		val cached = cache
		if (!force && cached != null && cached.account == character.account && cached.at.plus(ttl).isAfter(clock.instant())) {
			return cached.achievements
		}
		val fetched = fetchAll(character.account)
		cache = Cached(character.account, clock.instant(), fetched)
		return fetched
	}

	/** Every objective still open: its achievement is not completed and the objective is below its total. */
	suspend fun remaining(character: Character, force: Boolean = false): List<AchievementObjectiveProgress> =
		achievements(character, force)
			.filter { it.completedAt == null }
			.flatMap { achievement ->
				achievement.objectives
					.filter { it.progress < it.total }
					.map { objective ->
						AchievementObjectiveProgress(
							achievementCode = achievement.code,
							achievementName = achievement.name,
							type = objective.type,
							target = objective.target,
							progress = objective.progress,
							total = objective.total,
						)
					}
			}

	/**
	 * True when nothing is left to do. An empty list is NOT completion: the
	 * live catalog always has achievements, so an empty answer is a bad read,
	 * not a finished account.
	 */
	suspend fun allComplete(character: Character, force: Boolean = false): Boolean {
		val achievements = achievements(character, force)
		if (achievements.isEmpty()) return false
		return achievements.all { achievement ->
			achievement.completedAt != null || achievement.objectives.all { it.progress >= it.total }
		}
	}

	/** Drop the cached read: the next call fetches the live progress. */
	fun invalidate() {
		cache = null
	}

	/** Every achievement of the account, following pagination. */
	private suspend fun fetchAll(account: String): List<AccountAchievement> {
		val size = 100
		val first = gameApi.docs.accounts.achievements(account, page = 1, size = size)
		val rest = (2..first.pages).flatMap { page ->
			gameApi.docs.accounts.achievements(account, page = page, size = size).data
		}
		return first.data + rest
	}
}
