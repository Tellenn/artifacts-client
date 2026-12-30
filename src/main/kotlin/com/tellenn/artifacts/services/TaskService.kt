package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.task.RewardActionData
import org.springframework.stereotype.Service

/**
 * Task actions — **at a tasks master only**: every call assumes the character
 * stands on a tasks-master tile. Getting there is the caller's business
 * ([MovementService]); this service never moves anyone.
 *
 * Low-level: it calls the task action API directly and returns the
 * post-action character data embedded in the responses.
 */
@Service
class TaskService(
	private val gameApi: GameApi,
) {

	/** Accept the task the master offers (only with no current task). Returns the post-action character. */
	suspend fun new(character: Character): Character =
		gameApi.actions.tasks.new(character.name).character

	/** Cancel the current task — costs 1 tasks coin. Returns the post-action character. */
	suspend fun cancel(character: Character): Character =
		gameApi.actions.tasks.cancel(character.name).character

	/** Complete the finished task — the game grants [com.tellenn.artifacts.api.model.task.Rewards]. */
	suspend fun complete(character: Character): Character =
		gameApi.actions.tasks.complete(character.name).character

	/**
	 * Exchange [EXCHANGE_COST] tasks coins for one random reward (works at any
	 * tasks master). Returns the whole result: the drawn rewards matter as
	 * much as the post-action character ([TaskExchangeService] spends them).
	 */
	suspend fun exchange(character: Character): RewardActionData =
		gameApi.actions.tasks.exchange(character.name)

	companion object {
		/** The task currency: what a task cancel costs and the exchange takes. */
		const val TASKS_COIN = "tasks_coin"

		/** The tasks master's exchange price (official tasks concept page). */
		const val EXCHANGE_COST = 6

		/** Content code of the tasks master handing out monster tasks. */
		const val MONSTER_MASTER = "monsters"
	}
}
