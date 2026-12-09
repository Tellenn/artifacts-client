package com.tellenn.artifacts.simulation

/**
 * The response of `POST /simulation/local` (roadmap #19): the aggregate of one
 * Monte-Carlo batch, flat enough for the front-end to display directly.
 * [executionMillis] replaces the engine's [java.time.Duration] so the JSON
 * stays a plain number.
 */
data class SimulationView(
	val characterName: String,
	val monsterName: String,
	val battles: Int,
	val wins: Int,
	val losses: Int,
	/** Win rate in percent (0–100). */
	val winRate: Double,
	val hpLeftLowest: Int,
	val hpLeftMean: Double,
	val hpLeftHighest: Int,
	/** Mean turns across the won battles (0.0 when nothing was won). */
	val turnsToWinMean: Double,
	val consumablesTaken: Int,
	val executionMillis: Long,
	val xpMean: Double,
	val goldMean: Double,
	val drops: Map<String, Int>,
	val sampleBattle: SampleBattleView,
) {
	companion object {
		/** The front-end view of [report], keeping the sample log only when [includeLogs]. */
		fun from(report: SimulationReport, includeLogs: Boolean): SimulationView = SimulationView(
			characterName = report.characterName,
			monsterName = report.monsterName,
			battles = report.battles,
			wins = report.wins,
			losses = report.battles - report.wins,
			winRate = report.winRate,
			hpLeftLowest = report.hpLeftLowest,
			hpLeftMean = report.hpLeftMean,
			hpLeftHighest = report.hpLeftHighest,
			turnsToWinMean = report.turnsToWinMean,
			consumablesTaken = report.consumablesTaken,
			executionMillis = report.executionTime.toMillis(),
			xpMean = report.xpMean,
			goldMean = report.goldMean,
			drops = report.drops,
			sampleBattle = SampleBattleView.from(report.sampleBattle, includeLogs),
		)
	}
}

/** One example battle from the batch, its narration optional. */
data class SampleBattleView(
	val won: Boolean,
	val turns: Int,
	val hpLeft: Int,
	val consumablesTaken: Int,
	val xp: Int,
	val gold: Int,
	val drops: Map<String, Int>,
	/** Turn-by-turn narration; empty unless the request asked for logs. */
	val log: List<String>,
) {
	companion object {
		fun from(battle: SampleBattle, includeLogs: Boolean): SampleBattleView = SampleBattleView(
			won = battle.won,
			turns = battle.turns,
			hpLeft = battle.hpLeft,
			consumablesTaken = battle.consumablesTaken,
			xp = battle.xp,
			gold = battle.gold,
			drops = battle.drops,
			log = if (includeLogs) battle.log else emptyList(),
		)
	}
}
