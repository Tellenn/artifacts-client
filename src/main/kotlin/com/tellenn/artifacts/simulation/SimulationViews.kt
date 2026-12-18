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
	/** What the engine actually fought with, so a result is attributable to its loadout. */
	val loadout: SimulationLoadoutView,
) {
	companion object {
		/** The front-end view of [report], keeping the sample log only when [includeLogs]. */
		fun from(
			report: SimulationReport,
			includeLogs: Boolean,
			loadout: SimulationLoadoutView,
		): SimulationView = SimulationView(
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
			loadout = loadout,
		)
	}
}

/** Where one simulated equipment slot's item came from. */
enum class LoadoutSource {
	/** The character's live snapshot. */
	WORN,

	/** The request's gear overlay. */
	OVERLAY,
}

/** One equipment slot of a simulated loadout: the item that fought, and where it came from. */
data class LoadoutSlotView(
	val slot: String,
	/** The item code, null when the slot is empty. */
	val code: String?,
	val name: String?,
	val source: LoadoutSource,
)

/** One potion stack the simulated battles started with. */
data class PotionStackView(val code: String, val name: String, val quantity: Int)

/** The loadout the engine actually fought with: every equipment slot plus the potion stacks. */
data class SimulationLoadoutView(
	val slots: List<LoadoutSlotView>,
	val potions: List<PotionStackView>,
)

/** One bank (or worn) item the gear plan ranks: its combat score is against the target monster. */
data class GearOptionView(
	val code: String,
	val name: String,
	val level: Int,
	/** `GearScoring.combatAgainst(item, monster)`. */
	val score: Int,
	/** Units held in the bank (0 for a worn item). */
	val stock: Int,
)

/** One equipment slot of the plan: what is worn, what the bank offers, and the best choice. */
data class GearSlotPlanView(
	val slot: String,
	/** The item type this slot holds. */
	val type: String,
	/** The worn item, null when the slot is empty. */
	val worn: GearOptionView?,
	/** Equippable bank items, best score first. */
	val options: List<GearOptionView>,
	/** The best strictly-better code (stock-aware), null when nothing beats worn. */
	val best: String?,
)

/** The read-only bank plan for one character against one monster (roadmap #25). */
data class GearPlanView(
	val character: String,
	val monster: String,
	val monsterName: String,
	/** False when the bank read failed: options are empty and worn items only are reported. */
	val bankKnown: Boolean,
	val slots: List<GearSlotPlanView>,
)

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
