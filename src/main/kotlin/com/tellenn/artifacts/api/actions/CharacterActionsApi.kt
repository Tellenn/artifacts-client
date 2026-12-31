package com.tellenn.artifacts.api.actions

import com.tellenn.artifacts.api.ActionApiBase
import com.tellenn.artifacts.api.CharacterTimegates
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.action.CraftingRequest
import com.tellenn.artifacts.api.model.action.DeleteItemActionData
import com.tellenn.artifacts.api.model.action.EquipActionData
import com.tellenn.artifacts.api.model.action.EquipRequest
import com.tellenn.artifacts.api.model.action.FightRequest
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.MoveRequest
import com.tellenn.artifacts.api.model.action.RecyclingActionData
import com.tellenn.artifacts.api.model.action.RecyclingRequest
import com.tellenn.artifacts.api.model.action.RestActionData
import com.tellenn.artifacts.api.model.action.SkillActionData
import com.tellenn.artifacts.api.model.action.TransitionActionData
import com.tellenn.artifacts.api.model.action.UnequipRequest
import com.tellenn.artifacts.api.model.action.UseItemActionData
import com.tellenn.artifacts.api.model.action.ItemActionRequest
import com.tellenn.artifacts.api.model.combat.FightActionData

/**
 * Core character actions (`/my/{name}/action/...`): movement, rest, combat,
 * gathering, crafting, recycling, equipment and item use. All time-gated per character.
 */
class CharacterActionsApi(
	http: GameApiHttp,
	timegates: CharacterTimegates,
) : ActionApiBase(http, timegates) {

	/**
	 * Move the character to a tile. The [mapId] pins the exact destination
	 * map: without it the game resolves the coordinates against the
	 * character's *live* layer, so a caller whose snapshot layer went stale
	 * (manual play, another client) would target a tile it never chose —
	 * possibly a blocked one (the game's 596).
	 */
	suspend fun move(character: String, x: Int, y: Int, mapId: Int? = null): MoveActionData =
		act(character) {
			http.post("my/$character/action/move", http.encode(MoveRequest(x, y, mapId)))
		}

	/** "Execute a transition from the current map to another layer." */
	suspend fun transition(character: String): TransitionActionData =
		act(character) {
			http.post("my/$character/action/transition", null)
		}

	/** "Recovers hit points by resting. (1 second per 5 HP, minimum 3 seconds)" */
	suspend fun rest(character: String): RestActionData =
		act(character) {
			http.post("my/$character/action/rest", null)
		}

	/** "Equip multiple items on your character." */
	suspend fun equip(character: String, items: List<EquipRequest>): EquipActionData =
		act(character) {
			http.post("my/$character/action/equip", http.encode(items))
		}

	/** "Unequip multiple items on your character." */
	suspend fun unequip(character: String, items: List<UnequipRequest>): EquipActionData =
		act(character) {
			http.post("my/$character/action/unequip", http.encode(items))
		}

	/** "Use an item as a consumable." */
	suspend fun use(character: String, code: String, quantity: Int): UseItemActionData =
		act(character) {
			http.post("my/$character/action/use", http.encode(ItemActionRequest(code, quantity)))
		}

	/** "Delete an item from your character's inventory." */
	suspend fun delete(character: String, code: String, quantity: Int): DeleteItemActionData =
		act(character) {
			http.post("my/$character/action/delete", http.encode(ItemActionRequest(code, quantity)))
		}

	/** "Start a fight against a monster on the character's map." */
	suspend fun fight(character: String, participants: List<String> = emptyList()): FightActionData =
		act(character) {
			http.post("my/$character/action/fight", http.encode(FightRequest(participants)))
		}

	/** "Harvest a resource on the character's map." */
	suspend fun gathering(character: String): SkillActionData =
		act(character) {
			http.post("my/$character/action/gathering", null)
		}

	/** "Craft an item. The character must be on a map with a workshop." */
	suspend fun crafting(character: String, code: String, quantity: Int = 1): SkillActionData =
		act(character) {
			http.post("my/$character/action/crafting", http.encode(CraftingRequest(code, quantity)))
		}

	/** "Recycle an item to recover materials at a workshop." */
	suspend fun recycling(character: String, code: String, quantity: Int = 1, enhanced: Boolean = false): RecyclingActionData =
		act(character) {
			http.post("my/$character/action/recycling", http.encode(RecyclingRequest(code, quantity, enhanced)))
		}
}
