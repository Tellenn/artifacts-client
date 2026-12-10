package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.shared.CooledAction

/**
 * Base for the **action APIs**: every game action is cooldown-gated per character,
 * so all calls go through [act], which holds the character's [CharacterTimegate]
 * around the request and paces the next action.
 *
 * Concrete action APIs (move, fight, gather, craft, bank, …) extend this and expose
 * one suspend method per game action, returning the action's data payload.
 */
abstract class ActionApiBase(
	protected val http: GameApiHttp,
	private val timegates: CharacterTimegates,
) {
	protected suspend fun <T : CooledAction> act(character: String, block: suspend () -> T): T =
		timegates.forCharacter(character).execute(block)
}
