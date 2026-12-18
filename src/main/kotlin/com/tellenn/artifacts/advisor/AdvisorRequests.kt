package com.tellenn.artifacts.advisor

import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.CharacterRoster

/**
 * A combat craft advisor query: which craftable item(s) would let
 * [characterName] beat [monster]?
 *
 * Every field is optional with a default so Jackson can build the object
 * without a Kotlin module (the [com.tellenn.artifacts.simulation.SimulationRequest]
 * convention); [validated] enforces what is actually required.
 */
data class AdvisorQuery(
	val monster: String? = null,
	val character: String? = null,
	val maxSetSize: Int? = null,
	val craftableNow: Boolean? = null,
	val seed: Long? = null,
) {

	/** The requested monster code, required. */
	val monsterCode: String
		get() = requireNotNull(monster?.takeIf { it.isNotBlank() }) { "monster must not be blank" }

	/** The crew member to advise for: the fighter when the query names none. */
	val characterName: String
		get() = character?.takeIf { it.isNotBlank() } ?: fighter().name

	/** How many items one recommended set may hold (1..[MAX_SET_SIZE]). */
	val setSize: Int
		get() = maxSetSize ?: DEFAULT_SET_SIZE

	/** Only report options the bank can fully pay for. */
	val onlyCraftableNow: Boolean
		get() = craftableNow ?: false

	/** Reject an unusable query before any game read or simulation. */
	fun validated(): AdvisorQuery {
		monsterCode
		characterName
		require(character == null || character.isBlank() || CharacterRoster.byName(character) != null) {
			"unknown character \"$character\" (the roster is ${CharacterRoster.all.joinToString { it.name }})"
		}
		require(setSize in 1..MAX_SET_SIZE) {
			"maxSetSize must be between 1 and $MAX_SET_SIZE (was $setSize)"
		}
		return this
	}

	companion object {
		/** One item or a pair by default: a set is only searched when nothing single wins. */
		const val DEFAULT_SET_SIZE = 2

		/** The party cap is three: no recommended set needs more. */
		const val MAX_SET_SIZE = 3

		private fun fighter() = requireNotNull(CharacterRoster.byRole(CharacterRole.FIGHTER)) {
			"the roster has no fighter"
		}
	}
}
