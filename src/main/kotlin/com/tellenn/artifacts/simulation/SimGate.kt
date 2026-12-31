package com.tellenn.artifacts.simulation

/**
 * The crew's one engagement gate (owner doctrine, 2026-12-31): a monster is
 * only ever fought — task, roam, grind, event or group-up — when the local
 * simulation wins **every** [BATTLES] battles.
 *
 * History: the gate used to demand ≥90%, and the roam grind ran 200 battles
 * because a 30-battle unseeded sample at that threshold refuses a true-90%
 * fighter 35% of the time — pure noise that blacklisted killable monsters
 * (bugs.md, 2026-12-21). A 100% threshold dissolves that problem by
 * construction: the threshold sits where variance is one-sided, so an
 * uncertain win is *correctly* refused and a certain one samples 100%
 * whatever the rolls. One gate, one count, no per-lane drift.
 */
object SimGate {

	/** The win rate (percent) every engagement demands: only certain wins. */
	const val MIN_WIN_RATE = 100.0

	/** Battles one gate decision samples. */
	const val BATTLES = 30

	/** Whether a simulated [winRate] (percent) clears the engagement gate. */
	fun passes(winRate: Double): Boolean = winRate >= MIN_WIN_RATE
}
