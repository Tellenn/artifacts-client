package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Condition
import com.tellenn.artifacts.api.model.shared.ConditionOperator

/**
 * Whether [conditions] are satisfied by the [character] snapshot: `level` and
 * `gold` read the character's own stats, every other code the carried
 * quantity of that item. `eq`/`ne`/`gt`/`lt` compare, `cost`/`has_item`
 * require at least the value.
 *
 * Null when at least one condition depends on something the snapshot does not
 * carry (an achievement) and nothing is already known to fail: the caller
 * decides whether to let the game answer or to stay safe.
 */
fun conditionsMet(character: Character, conditions: List<Condition>): Boolean? {
	var unknown = false
	for (condition in conditions) {
		when (conditionMet(character, condition)) {
			true -> Unit
			false -> return false
			null -> unknown = true
		}
	}
	return if (unknown) null else true
}

/** One condition against the snapshot; null when it cannot be evaluated locally. */
fun conditionMet(character: Character, condition: Condition): Boolean? {
	val held = when (condition.code) {
		LEVEL -> character.level
		GOLD -> character.gold
		else -> character.inventory.filter { it.isOccupied && it.code == condition.code }.sumOf { it.quantity }
	}
	return when (condition.operator) {
		ConditionOperator.COST, ConditionOperator.HAS_ITEM -> held >= condition.value
		ConditionOperator.EQ -> held == condition.value
		ConditionOperator.NE -> held != condition.value
		ConditionOperator.GT -> held > condition.value
		ConditionOperator.LT -> held < condition.value
		ConditionOperator.ACHIEVEMENT_UNLOCKED -> null
	}
}

/** Condition code for the character's level. */
private const val LEVEL = "level"

/** Condition code for carried gold. */
private const val GOLD = "gold"
