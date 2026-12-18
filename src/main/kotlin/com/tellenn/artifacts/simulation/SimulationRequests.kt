package com.tellenn.artifacts.simulation

/**
 * The body of `POST /simulation/local` (roadmap #19): one simulation order
 * from the front-end.
 *
 * The front-end decides the loadout (it may auto-pick the best bank gear for
 * the monster or let the user hand-pick it) and sends it here; this backend
 * only simulates what the request describes.
 *
 * - [character] / [monster] — the crew member's name and the monster's code,
 *   both upstream catalog keys;
 * - [runs] — how many battles the Monte-Carlo batch simulates;
 * - [seed] — optional, makes the whole batch reproducible;
 * - [includeLogs] — keep the sample battle's turn-by-turn narration in the
 *   response (dropped by default to keep it light);
 * - [gear] — optional equipment overlay: slot wire name → item code, on top of
 *   the live snapshot (see [GearLoadout.SLOTS]); a slot left out keeps what is worn;
 * - [potions] — optional utility loadout (potion code → equipped quantity)
 *   replacing the equipped one (at most two stacks, as the game has two
 *   utility slots).
 *
 * Every field is optional with a default so Jackson can build the object
 * without a Kotlin module (the [com.tellenn.artifacts.command.ManualCommand]
 * convention); [validated] enforces what is actually required.
 */
data class SimulationRequest(
	val character: String? = null,
	val monster: String? = null,
	val runs: Int? = null,
	val seed: Long? = null,
	val includeLogs: Boolean? = null,
	val gear: Map<String, String>? = null,
	val potions: Map<String, Int>? = null,
) {

	/** The requested character, required. */
	val characterName: String get() = requireNotNull(character) { "character must not be blank" }

	/** The requested monster code, required. */
	val monsterCode: String get() = requireNotNull(monster) { "monster must not be blank" }

	/** The battle count, defaulting to [DEFAULT_RUNS]. */
	val runCount: Int get() = runs ?: DEFAULT_RUNS

	/** Whether the sample battle's narration is kept, off by default. */
	val keepLogs: Boolean get() = includeLogs == true

	/** The equipment overlay, empty by default. */
	val gearOverlay: Map<String, String> get() = gear.orEmpty()

	/** This request checked for shape errors, or an [IllegalArgumentException] naming the first one. */
	fun validated(): SimulationRequest {
		characterName
		monsterCode
		require(runCount in 1..MAX_RUNS) { "runs must be between 1 and $MAX_RUNS (was $runCount)" }
		gearOverlay.forEach { (slot, code) ->
			require(slot in GearLoadout.SLOTS) {
				"unknown gear slot '$slot' (expected one of ${GearLoadout.SLOTS.keys.joinToString()})"
			}
			require(code.isNotBlank()) { "gear item code for '$slot' must not be blank" }
		}
		potions?.let { stacks ->
			require(stacks.size <= PotionResolver.UTILITY_SLOTS) {
				"at most ${PotionResolver.UTILITY_SLOTS} potion stacks fit the utility slots (was ${stacks.size})"
			}
			stacks.forEach { (code, quantity) ->
				require(code.isNotBlank()) { "potion code must not be blank" }
				require(quantity in 1..PotionResolver.MAX_UTILITY_QUANTITY) {
					"potion '$code' quantity must be between 1 and ${PotionResolver.MAX_UTILITY_QUANTITY} (was $quantity)"
				}
			}
		}
		return this
	}

	companion object {
		/** Battles per request when the caller does not say. */
		const val DEFAULT_RUNS = 100

		/** Upper bound per request: the engine runs one coroutine per battle. */
		const val MAX_RUNS = 10_000
	}
}

/**
 * The body of `POST /simulation/gear-plan`: whose bank gear to rank, against
 * which monster. Both fields are required; every field is optional in the type
 * so Jackson can build it without a Kotlin module.
 */
data class GearPlanRequest(
	val character: String? = null,
	val monster: String? = null,
) {

	val characterName: String
		get() = requireNotNull(character?.takeIf { it.isNotBlank() }) { "character must not be blank" }

	val monsterCode: String
		get() = requireNotNull(monster?.takeIf { it.isNotBlank() }) { "monster must not be blank" }

	fun validated(): GearPlanRequest {
		characterName
		monsterCode
		return this
	}
}
