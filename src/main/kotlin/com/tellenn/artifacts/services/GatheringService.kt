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
	suspend fun gatherUntilFull(character: Character): Character =
		gatherUntil(character, character.inventoryMaxItems)

	/**
	 * Harvest until [target] inventory slots are occupied (a target at or
	 * above the capacity means "until full"). A character already holding
	 * [target] occupied slots gathers nothing. The caller picks the target —
	 * a gather-then-craft pass stops short of full to keep room for the
	 * crafted output.
	 */
	suspend fun gatherUntil(character: Character, target: Int): Character {
		var current = character
		while (!isFull(current) && occupiedSlots(current) < target) {
			current = gather(current)
		}
		return current
	}

	/** Whether every inventory slot is occupied (listed empty slots are free space). */
	fun isFull(character: Character): Boolean =
		occupiedSlots(character) >= character.inventoryMaxItems

	/** How many inventory slots hold something (listed empty slots are free space). */
	fun occupiedSlots(character: Character): Int =
		character.inventory.count { it.isOccupied }
}
