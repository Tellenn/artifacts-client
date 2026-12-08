package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import org.springframework.stereotype.Service

/**
 * Harvesting the resource hosted on the character's tile.
 *
 * Low-level: it calls the gathering action API directly. Each harvest drops
 * into its own inventory slot (the game stacks only in the bank), so the
 * inventory fills slot by slot — that is what makes "until full" terminate.
 */
@Service
class GatheringService(
	private val gameApi: GameApi,
) {

	/** One harvest of the tile's resource. Returns the post-harvest character. */
	suspend fun gather(character: Character): Character =
		gameApi.actions.characters.gathering(character.name).character

	/**
	 * Harvest repeatedly until the inventory is full (occupied slots =
	 * capacity); a character already parked full gathers nothing. Returns the
	 * post-harvest character — the game paces the calls through the
	 * per-character cooldown timegate.
	 */
	suspend fun gatherUntilFull(character: Character): Character {
		var current = character
		while (!isFull(current)) {
			current = gather(current)
		}
		return current
	}

	/** Whether every inventory slot is occupied (listed empty slots are free space). */
	fun isFull(character: Character): Boolean =
		character.inventory.count { it.isOccupied } >= character.inventoryMaxItems
}
