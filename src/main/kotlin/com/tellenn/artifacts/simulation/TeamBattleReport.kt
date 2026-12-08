package com.tellenn.artifacts.simulation

/**
 * One group fight's outcome (roadmap #4 group-up, simulated in #7):
 * won or lost, turns, HP left per character, XP per character and the
 * narrated log. Local-only object, no upstream counterpart.
 */
data class TeamSampleBattle(
	val won: Boolean,
	val turns: Int,
	/** HP left per character, 0 for the fallen. */
	val survivorsHp: Map<String, Int>,
	/** Group-XP reward per character (floored average team level, own wisdom). */
	val xpPerCharacter: Map<String, Int>,
	val log: List<String>,
)

/** Aggregate of one group-fight simulation batch. */
data class TeamSimulationReport(
	val teamNames: List<String>,
	val monsterName: String,
	val battles: Int,
	val wins: Int,
	/** Win rate in percent (0–100) — the boss gate's input. */
	val winRate: Double,
	/** Mean turns across the WON battles (0.0 when nothing was won). */
	val turnsToWinMean: Double,
	val sampleBattle: TeamSampleBattle,
)
