package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.monster.Monster
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * The battle simulator orchestrator (roadmap feature #7): fetches the combatant
 * data, then runs the local fight engine ([BattleEngine]) many times and
 * aggregates the outcomes.
 *
 * Everything runs in coroutines: the character and monster fetches go out
 * concurrently, and the simulation batch will run one coroutine per battle.
 */
class BattleSimulator(private val gameApi: GameApi) {

	/**
	 * Fetches both combatants' data concurrently.
	 *
	 * The character snapshot carries equipment-aggregated stats (its `attack_*`
	 * are *base* attacks; the engine applies the `dmg`/`dmg_*` bonuses itself,
	 * as upstream does). The monster comes from the catalog by code.
	 *
	 * @return the character and the monster, ready for [BattleEngine.simulateRound].
	 */
	suspend fun fetchBattleData(characterName: String, monsterCode: String): Pair<Character, Monster> =
		coroutineScope {
			val character = async { gameApi.docs.characters.get(characterName) }
			val monster = async { gameApi.docs.monsters.get(monsterCode) }
			character.await() to monster.await()
		}
}
