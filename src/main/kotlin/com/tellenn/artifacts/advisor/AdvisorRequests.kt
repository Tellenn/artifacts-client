package com.tellenn.artifacts.advisor

import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.simulation.GearLoadout

/**
 * A combat craft advisor query: which item(s) would let [characterName] beat
 * [monster] cheapest first, and what is craftable of them?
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
	/** Equipment overlay (slot wire name → item code) on top of the live snapshot, like the simulation's. */
	val gear: Map<String, String>? = null,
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

	/** The equipment overlay applied to the baseline, empty by default. */
	val gearOverlay: Map<String, String>
		get() = gear.orEmpty()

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
		gearOverlay.forEach { (slot, code) ->
			require(slot in GearLoadout.SLOTS) {
				"unknown gear slot '$slot' (expected one of ${GearLoadout.SLOTS.keys.joinToString()})"
			}
			require(code.isNotBlank()) { "gear item code for '$slot' must not be blank" }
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
