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
 * Everything runs in coroutines: the character, monster and potion-catalog
 * fetches go out concurrently, and the simulation batch runs one coroutine per
 * battle.
 */
class BattleSimulator(private val gameApi: GameApi) {

	/** The fetched inputs for one simulation: both combatants plus the character's equipped potions. */
	data class BattleData(
		val character: Character,
		val monster: Monster,
		/** Equipped utility potions, decoded from the item catalog. */
		val potions: List<EquippedPotion>,
	)

	/**
	 * Fetches the simulation inputs concurrently.
	 *
	 * The character snapshot carries equipment-aggregated stats (its `attack_*`
	 * are *base* attacks; the engine applies the `dmg`/`dmg_*` bonuses itself,
	 * as upstream does). The monster comes from the catalog by code. The
	 * character's utility slots are resolved against the item catalog so the
	 * engine knows what each equipped potion does.
	 */
	suspend fun fetchBattleData(characterName: String, monsterCode: String): BattleData = coroutineScope {
		val character = async { gameApi.docs.characters.get(characterName) }
		val monster = async { gameApi.docs.monsters.get(monsterCode) }
		val potions = async {
			val snapshot = character.await()
			utilityStacks(snapshot).map { (code, quantity) ->
				EquippedPotion.fromItem(gameApi.docs.items.get(code), quantity)
			}
		}
		BattleData(character.await(), monster.await(), potions.await())
	}

	/** The character's utility slots as (item code, equipped quantity), blanks skipped. */
	private fun utilityStacks(character: Character): List<Pair<String, Int>> =
		listOf(
			character.utility1Slot to character.utility1SlotQuantity,
			character.utility2Slot to character.utility2SlotQuantity,
		).filter { (code, _) -> code.isNotBlank() }
}
