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
	/** Consumables (utility slots) consumed across the whole batch. */
	val consumablesTaken: Int,
	/** Wall-clock time the whole simulation took. */
	val executionTime: Duration,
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
	appendLine("HP left           : lowest ${report.hpLeftLowest} · mean ${avg(report.hpLeftMean)} · highest ${report.hpLeftHighest}")
	appendLine("Consumables taken : ${report.consumablesTaken} — not simulated yet")
	appendLine()
	appendLine("--- Sample battle: ${if (report.sampleBattle.won) "win" else "loss"}, ${report.sampleBattle.turns} turns ---")
	report.sampleBattle.log.forEach { appendLine(it) }
}

private fun pct(value: Double): String = "%.1f".format(Locale.ROOT, value) + "%"
private fun avg(value: Double): String = "%.1f".format(Locale.ROOT, value)
