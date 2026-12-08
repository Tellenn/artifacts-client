package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.raid.Raid
import com.tellenn.artifacts.simulation.TeamPotions
import kotlinx.coroutines.CompletableDeferred
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** The phases of one raid run, driven forward by the participants' passes. */
enum class RaidPhase {
	/** Traveling to the raid map, gearing up and healing to full. */
	PREPARING,

	/** The leader may fight; everyone is rested. */
	FIGHTING,

	/** A fight just happened: everyone rests before the next one. */
	RESTING,

	/** The run is over (raid ended, boss dead, a character fell, or prep timed out). */
	DONE,
}

/**
 * One raid run for the fixed trio (roadmap #9): the raid being fought, its
 * boss, the raid map and the shared coordination state between the three
 * character loops. Local-only object, no upstream counterpart.
 */
class RaidEncounter(
	val raid: Raid,
	val boss: Monster,
	val target: GameMap,
	val leader: String,
	val participants: List<String>,
	/** When the plan was armed — the preparation timeout is measured from it. */
	val armedAt: Instant,
	/** The potion loadout the survival gate resolved (empty when the team needs none). */
	val potions: TeamPotions = emptyMap(),
) {

	/** Characters that reached the raid map, geared and healed. */
	val ready: MutableSet<String> = ConcurrentHashMap.newKeySet()

	/** Characters that rested since the last fight. */
	val rested: MutableSet<String> = ConcurrentHashMap.newKeySet()

	@Volatile
	var phase: RaidPhase = RaidPhase.PREPARING

	/** Fights led so far (observability). */
	@Volatile
	var fights: Int = 0

	private val finished = CompletableDeferred<Unit>()

	/** Completed once the run ends, whichever side ends it first. */
	val done: CompletableDeferred<Unit> get() = finished

	/** End the run: the participants go back to their jobs on their next pass. */
	fun finish() {
		phase = RaidPhase.DONE
		finished.complete(Unit)
	}
}
