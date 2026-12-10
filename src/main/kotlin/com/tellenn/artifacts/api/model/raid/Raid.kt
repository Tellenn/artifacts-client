package com.tellenn.artifacts.api.model.raid

import com.tellenn.artifacts.api.model.shared.SimpleItem
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** RaidStatus — the current status of a raid or raid instance. */
@Serializable
enum class RaidStatus {
	@SerialName("upcoming") UPCOMING,
	@SerialName("active") ACTIVE,
	@SerialName("finished_success") FINISHED_SUCCESS,
	@SerialName("finished_failure") FINISHED_FAILURE,
}

/** RaidWeekday — a UTC weekday on which a raid opens. */
@Serializable
enum class RaidWeekday {
	@SerialName("monday") MONDAY,
	@SerialName("tuesday") TUESDAY,
	@SerialName("wednesday") WEDNESDAY,
	@SerialName("thursday") THURSDAY,
	@SerialName("friday") FRIDAY,
	@SerialName("saturday") SATURDAY,
	@SerialName("sunday") SUNDAY,
}

/** RaidInstanceResult — the final result of a raid instance. */
@Serializable
enum class RaidInstanceResult {
	@SerialName("success") SUCCESS,
	@SerialName("failure") FAILURE,
}

/** RaidScheduleSchema — the weekly raid opening schedule. */
@Serializable
data class RaidSchedule(
	val weekdays: List<RaidWeekday>,
	@SerialName("start_hour_utc") val startHourUtc: Int = 0,
	@SerialName("start_minute_utc") val startMinuteUtc: Int = 0,
	@SerialName("duration_hours") val durationHours: Int = 24,
)

/** RaidDamageRewardSchema — items granted for cumulative raid damage. */
@Serializable
data class RaidDamageReward(
	@SerialName("damage_per_reward") val damagePerReward: Int,
	@SerialName("max_rewards") val maxRewards: Int? = null,
	val items: List<SimpleItem> = emptyList(),
)

/** RaidRankRewardSchema — items granted for a leaderboard rank bracket. */
@Serializable
data class RaidRankReward(
	@SerialName("min_rank") val minRank: Int,
	@SerialName("max_rank") val maxRank: Int,
	val items: List<SimpleItem> = emptyList(),
)

/** RaidRewardsSchema — reward rules for a raid. */
@Serializable
data class RaidRewards(
	@SerialName("damage_rewards") val damageRewards: List<RaidDamageReward> = emptyList(),
	val leaderboard: List<RaidRankReward> = emptyList(),
)

/** RaidInstanceSchema — one weekly raid instance. */
@Serializable
data class RaidInstance(
	@SerialName("starts_at") val startsAt: String,
	@SerialName("ends_at") val endsAt: String,
	val status: RaidStatus,
	@SerialName("total_hp") val totalHp: Int,
	@SerialName("remaining_hp") val remainingHp: Int,
	@SerialName("participant_count") val participantCount: Int = 0,
	@SerialName("ended_at") val endedAt: String? = null,
	val result: RaidInstanceResult? = null,
	@SerialName("rewards_distributed_at") val rewardsDistributedAt: String? = null,
)

/** RaidSchema — a raid catalog entry. */
@Serializable
data class Raid(
	val code: String,
	val name: String,
	val description: String? = null,
	val monster: String,
	val schedule: RaidSchedule,
	val rewards: RaidRewards? = null,
	val status: RaidStatus,
	@SerialName("next_start_at") val nextStartAt: String,
	@SerialName("participant_count") val participantCount: Int = 0,
	@SerialName("active_instance") val activeInstance: RaidInstance? = null,
	@SerialName("latest_instance") val latestInstance: RaidInstance? = null,
)

/** RaidLeaderboardEntrySchema — one account's raid leaderboard entry. */
@Serializable
data class RaidLeaderboardEntry(
	val position: Int,
	val account: String,
	val points: Int,
)
