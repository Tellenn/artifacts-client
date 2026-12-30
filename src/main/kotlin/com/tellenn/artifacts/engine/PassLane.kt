package com.tellenn.artifacts.engine

/**
 * One rung of a character's pass ladder: a steering activity that may own a
 * pass before the character's job does. The engine walks the ladder in
 * wiring order and the first lane whose [step] returns true consumes the
 * pass; the job (a [CharacterJob] is a lane) always does, so the ladder
 * always ends.
 *
 * The ladder's order — manual orders → raids → world events → group-ups →
 * endgame → the job — is **wiring, not code**: it lives in
 * [EngineConfiguration]'s `jobEngine` bean, so adding or re-ranking a lane
 * never touches the engine.
 */
interface PassLane {

	/** Which lane this is — typed identity, carried by the pass metrics. */
	val kind: PassKind

	/**
	 * The objective label published while the lane runs, or null when the
	 * lane reports its own objectives (the manual, raid and event lanes do)
	 * or none: the engine publishes the label before the step and clears it
	 * after, so it never outlives the pass.
	 */
	val label: String?

	/**
	 * One action-granular step for the character [name]. True when the lane
	 * consumed the pass — the ladder stops there and the next pass
	 * re-evaluates from the top; false when the lane is not concerned and
	 * the next rung runs. [objective] lets the lane report what it is doing
	 * through the pass; a lane that reports elsewhere (or not at all)
	 * ignores it.
	 */
	suspend fun step(name: String, objective: PassObjective = PassObjective.NONE): Boolean
}