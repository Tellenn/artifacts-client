package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.action.EquipRequest
import com.tellenn.artifacts.api.model.action.UnequipRequest
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import org.springframework.stereotype.Service

/**
 * Equipment actions: wearing and removing gear. Low-level: it calls the
 * equip/unequip action API directly and returns the post-action character
 * data; getting to a bank, choosing what to wear — the caller's business
 * ([TaskGearService]).
 */
@Service
class EquipmentService(
	private val gameApi: GameApi,
) {

	/**
	 * Wear [items] (one request per slot). The gear replaced by the equips
	 * lands in the character's inventory — banking it is the caller's
	 * business. Returns the post-equip character.
	 */
	suspend fun equip(character: Character, items: List<EquipRequest>): Character =
		gameApi.actions.characters.equip(character.name, items).character

	/** Remove [items] into the inventory. Returns the post-unequip character. */
	suspend fun unequip(character: Character, items: List<UnequipRequest>): Character =
		gameApi.actions.characters.unequip(character.name, items).character

	/** One catalog item by code — its level, type and effects are the gear data. */
	suspend fun item(code: String): Item = gameApi.docs.items.get(code)
}
