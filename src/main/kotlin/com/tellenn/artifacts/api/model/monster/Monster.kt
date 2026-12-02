package com.tellenn.artifacts.api.model.monster

import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** MonsterType — the category of a monster. */
@Serializable
enum class MonsterType {
	@SerialName("normal") NORMAL,
	@SerialName("elite") ELITE,
	@SerialName("boss") BOSS,
	@SerialName("raid_boss") RAID_BOSS,
}

/** MonsterSchema — a monster catalog entry. */
@Serializable
data class Monster(
	val name: String,
	val code: String,
	val level: Int,
	val type: MonsterType,
	val hp: Int,
	@SerialName("attack_fire") val attackFire: Int,
	@SerialName("attack_earth") val attackEarth: Int,
	@SerialName("attack_water") val attackWater: Int,
	@SerialName("attack_air") val attackAir: Int,
	@SerialName("res_fire") val resFire: Int,
	@SerialName("res_earth") val resEarth: Int,
	@SerialName("res_water") val resWater: Int,
	@SerialName("res_air") val resAir: Int,
	@SerialName("critical_strike") val criticalStrike: Int,
	val initiative: Int,
	val effects: List<SimpleEffect> = emptyList(),
	@SerialName("min_gold") val minGold: Int,
	@SerialName("max_gold") val maxGold: Int,
	val drops: List<DropRate>,
)
