package com.tellenn.artifacts.simulation

import java.time.Duration
import java.util.Locale

/**
 * Aggregate outcome of one simulation batch — the data behind the printed
 * battle report. Local-only object, no upstream counterpart.
 */
data class SimulationReport(
	val characterName: String,
	val monsterName: String,
	/** How many battles the batch simulated. */
	val battles: Int,
	val wins: Int,
	/** Win rate in percent (0–100). */
	val winRate: Double,
	/** Character HP left after a battle: lowest, mean and highest seen. */
	val hpLeftLowest: Int,
	val hpLeftMean: Double,
	val hpLeftHighest: Int,
	/** Mean turns across the WON battles (0.0 when nothing was won) — how fast kills happen. */
	val turnsToWinMean: Double = 0.0,
	/** Consumables (utility slots) consumed across the whole batch. */
	val consumablesTaken: Int,
	/** Wall-clock time the whole simulation took. */
	val executionTime: Duration,
	/** Mean XP per won battle. */
	val xpMean: Double,
	/** Mean gold per won battle. */
	val goldMean: Double,
	/** Total drops across the batch: item code to total quantity. */
	val drops: Map<String, Int>,
	/** One narrated battle shown as an example of how fights play out. */
	val sampleBattle: SampleBattle,
)

/**
 * One example battle: a short fight log plus the outcome. The engine will fill
 * the log with turn-by-turn narration (attack element, damage, crit, HP after).
 */
data class SampleBattle(
	val won: Boolean,
	val turns: Int,
	/** Character HP left at the end of the battle. */
	val hpLeft: Int,
	/** Potions drunk during this fight — fight-start boosts plus mid-fight restores. */
	val consumablesTaken: Int,
	/** XP gained from the win (0 on a loss). */
	val xp: Int,
	/** Gold looted from the win (0 on a loss). */
	val gold: Int,
	/** Items looted from the win: item code to quantity (empty on a loss). */
	val drops: Map<String, Int>,
	val log: List<String>,
)

/** Renders the report as the println block the harness shows. */
fun renderReport(report: SimulationReport): String = buildString {
	val losses = report.battles - report.wins
	appendLine("=== Battle simulation — ${report.characterName} vs ${report.monsterName} ===")
	appendLine("Battles simulated : ${report.battles}")
	appendLine("Execution time     : ${report.executionTime.toMillis()} ms")
	appendLine()
	appendLine("Win rate          : ${pct(report.winRate)} (${report.wins} wins / $losses losses)")
	appendLine("Turns to win      : ${avg(report.turnsToWinMean)} mean")
	appendLine("HP left           : lowest ${report.hpLeftLowest} · mean ${avg(report.hpLeftMean)} · highest ${report.hpLeftHighest}")
	appendLine("Consumables taken : ${report.consumablesTaken} (${avg2(report.consumablesTaken.toDouble() / report.battles)}/battle)")
	appendLine("XP gained         : mean ${avg(report.xpMean)} per win")
	appendLine("Gold looted       : mean ${avg(report.goldMean)} per win")
	appendLine("Drops             : ${report.drops.entries.sortedByDescending { it.value }.joinToString { "${it.key} ×${it.value}" }.ifEmpty { "none" }}")
	appendLine()
	appendLine("--- Sample battle: ${if (report.sampleBattle.won) "win" else "loss"}, ${report.sampleBattle.turns} turns ---")
	report.sampleBattle.log.forEach { appendLine(it) }
}

private fun pct(value: Double): String = "%.1f".format(Locale.ROOT, value) + "%"
private fun avg(value: Double): String = "%.1f".format(Locale.ROOT, value)
private fun avg2(value: Double): String = "%.2f".format(Locale.ROOT, value)
