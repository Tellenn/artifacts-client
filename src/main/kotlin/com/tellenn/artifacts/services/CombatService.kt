package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.combat.FightActionData
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant

/** One unit of carried food: the item [code] and the HP it restores. */
data class FoodUnit(val code: String, val heal: Int)

/**
 * Chooses which carried food units to eat for [missing] HP: the subset whose
 * total heal covers it with the least overshoot (an exact cover always wins),
 * or everything when the bag cannot cover it at all. Nothing to eat for no
 * missing HP or an empty bag.
 */
fun planFood(units: List<FoodUnit>, missing: Int): List<FoodUnit> {
	if (missing <= 0 || units.isEmpty()) return emptyList()
	if (units.sumOf { it.heal } < missing) return units
	// Subset-sum over reachable totals, capped just past the target: the first
	// reachable total at or over [missing] is the minimal overshoot.
	val cap = missing + units.maxOf { it.heal }
	val subsets = arrayOfNulls<List<FoodUnit>>(cap + 1)
	subsets[0] = emptyList()
	for (unit in units) {
		for (total in cap downTo unit.heal) {
			val previous = subsets[total - unit.heal] ?: continue
			if (subsets[total] == null) subsets[total] = previous + unit
		}
	}
	return (missing..cap).firstNotNullOfOrNull { subsets[it] } ?: units
}

/**
 * Combat actions: fighting the monster hosted on the character's tile, and
 * recovering hit points from carried food before resting. Low-level: it calls
 * the action API directly and returns the post-action character data; moving
 * to the monster is the caller's business ([MovementService]).
 *
 * Every fight goes through here (solo, group-up, raid), so the win/loss metric
 * is counted once, at the one place that sees the result.
 */
@Service
class CombatService(
	private val gameApi: GameApi,
	/** Re-walking to the fought tile when a 598 proves the snapshot drifted ([fightAt]). */
	private val movement: MovementService,
	private val catalog: ConsumableCatalog = ConsumableCatalog.Empty,
	private val metrics: ArtifactsClientMetrics = ArtifactsClientMetrics.NONE,
) {

	private val log = LoggerFactory.getLogger(CombatService::class.java)

	/**
	 * Start a fight against the monster on the character's tile. Solo fights
	 * only (v1): returns the fighter's post-fight data, picked from the
	 * response's participants.
	 */
	suspend fun fight(character: Character): Character {
		val result = gameApi.actions.characters.fight(character.name)
		metrics.combatFight(result.fight.result.name.lowercase(), "solo")
		return result.characters.first { it.name == character.name }
	}

	/**
	 * One fight against the monster hosted on the tile the caller walked the
	 * character to ([standing]), recovering once from snapshot drift: a 598
	 * "Monster not found on this map" first means the character's real
	 * position is not the snapshot's (manual play, another lane parked it
	 * elsewhere — the fight action carries no monster code, the game fights
	 * whatever lives where the character actually stands). The character is
	 * re-read live — refreshing the shared snapshot store — re-walked to
	 * [standing], and the fight retried. A 598 the live read confirms from
	 * the same position is a genuine despawn and propagates for the
	 * caller's own handling (the task cycle re-walks to another tile,
	 * bounded; the grind lane gives the chunk back).
	 */
	suspend fun fightAt(character: Character, standing: GameMap): Character = try {
		fight(character)
	} catch (refused: GameApiException) {
		if (refused.statusCode != MONSTER_NOT_FOUND) throw refused
		val live = gameApi.docs.characters.refresh(character.name)
		if (live.mapId == character.mapId && live.x == character.x && live.y == character.y) throw refused
		fight(movement.moveTo(live, standing))
	}

	/**
	 * Team fight (group-up, raid): the full result is returned for the
	 * caller's log, and the outcome is counted under its [mode] too.
	 */
	suspend fun fightTeam(name: String, participants: List<String>, mode: String): FightActionData {
		val result = gameApi.actions.characters.fight(name, participants)
		metrics.combatFight(result.fight.result.name.lowercase(), mode)
		// The fight action only cools the leader down, but the game cools every
		// participant: read their cooldowns back and record them on their own
		// timegates, or their next action races the cooldown (499).
		(participants - name).forEach { participant ->
			runCatching { gameApi.docs.characters.get(participant) }
				.onSuccess { character ->
					character.cooldownExpiration?.let { gameApi.recordCooldown(participant, Instant.parse(it)) }
				}
				.onFailure { log.warn("Could not record {}'s team-fight cooldown: {}", participant, it.message) }
		}
		return result
	}

	/**
	 * Recover hit points: eat the carried food that covers the missing HP
	 * best, then rest for the remainder. A downed character is recovered the
	 * same way: the game respawns it at 1 HP, so food still applies before
	 * the rest.
	 *
	 * Only food whose use conditions the snapshot meets is eaten (a food above
	 * the character's level is left in the bag), and a use the game still
	 * refuses with 496 falls back to resting instead of failing the pass.
	 *
	 * Eating is one 3-second action per item code however many units it
	 * consumes, so the plan is batched per code instead of spending a
	 * cooldown per unit. Resting costs 1 second per 1% of missing HP (the
	 * game's own cooldown, enforced by the timegate).
	 */
	suspend fun recover(character: Character): Character {
		if (character.hp >= character.maxHp) return character
		val missing = character.maxHp - character.hp
		val planned = planFood(carriedFood(character), missing)
		var current = character
		for ((code, units) in planned.groupBy { it.code }) {
			try {
				current = gameApi.actions.characters.use(current.name, code, units.size).character
			} catch (refused: GameApiException) {
				if (refused.statusCode != CONDITIONS_NOT_MET) throw refused
				log.warn(
					"{} cannot use \"{}\" ({}): resting instead.",
					current.name, code, refused.error?.message ?: refused.message,
				)
				break
			}
		}
		return if (current.hp < current.maxHp) gameApi.actions.characters.rest(current.name).character else current
	}

	/**
	 * Recover (food, then rest — [recover]) until the character is back above
	 * [REST_HP_RATIO] of max HP: the crew's one recovery threshold, shared by
	 * every combat lane, below which nobody fights again. A healthy character
	 * is returned untouched.
	 */
	suspend fun restIfWounded(character: Character): Character {
		var current = character
		while (current.hp < REST_HP_RATIO * current.maxHp) {
			log.info("{} is at {}/{} HP — recovering before the next fight.", current.name, current.hp, current.maxHp)
			current = recover(current)
		}
		return current
	}

	/**
	 * Every carried unit of usable food, expanded per unit so the planner can
	 * pick exact covers: a food whose use conditions the snapshot knows are
	 * not met is skipped.
	 */
	private suspend fun carriedFood(character: Character): List<FoodUnit> {
		val food = catalog.food()
		return character.inventory.filter { it.isOccupied }.flatMap { slot ->
			val entry = food[slot.code] ?: return@flatMap emptyList()
			if (conditionsMet(character, entry.item.conditions) == false) return@flatMap emptyList()
			List(slot.quantity) { FoodUnit(slot.code, entry.heal) }
		}
	}

	companion object {
		/** Below this fraction of max HP, the crew recovers before fighting again. */
		const val REST_HP_RATIO = 0.55
	}
}

/** The game's "conditions not met" status: the item's use conditions refuse it. */
private const val CONDITIONS_NOT_MET = 496

/** The game's "Monster not found on this map" status: the character's real map hosts no monster. */
private const val MONSTER_NOT_FOUND = 598
