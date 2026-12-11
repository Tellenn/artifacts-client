package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import org.springframework.stereotype.Service

/**
 * Harvesting the resource hosted on the character's tile.
 *
 * Low-level: it calls the gathering action API directly. Each harvest drops
 * into its own inventory slot (the game stacks only in the bank), so the
 * inventory fills slot by slot — that is what makes "until near full"
 * terminate.
 */
@Service
class GatheringService(
	private val gameApi: GameApi,
) {

	/** One harvest of the tile's resource. Returns the post-harvest character. */
	suspend fun gather(character: Character): Character =
		gameApi.actions.characters.gathering(character.name).character

	/**
	 * Harvest repeatedly until the bag reaches its unload threshold
	 * ([InventoryFill.target] — 80% of the capacity by default, leaving room
	 * for the pass's craft output and its bank trip); a character already at
	 * the threshold gathers nothing. Returns the post-harvest character — the
	 * game paces the calls through the per-character cooldown timegate.
	 */
	suspend fun gatherUntilNearFull(character: Character): Character =
		gatherUntil(character, InventoryFill.target(character))

	/**
	 * Harvest until [target] inventory slots are occupied, capped at the
	 * unload threshold ([InventoryFill.target]): a target at or above it
	 * means "until near full", never "until the game rejects an action". A
	 * character already holding enough slots gathers nothing. The caller
	 * picks the target — a gather-then-craft pass stops short of the
	 * threshold to keep room for the crafted output.
	 */
	suspend fun gatherUntil(character: Character, target: Int): Character {
		val limit = minOf(target, InventoryFill.target(character))
		var current = character
		while (occupiedSlots(current) < limit) {
			current = gather(current)
		}
		return current
	}

	/** Whether the bag reached its unload threshold ([InventoryFill.isNearFull]). */
	fun isNearFull(character: Character): Boolean = InventoryFill.isNearFull(character)

	/** How many inventory slots hold something (listed empty slots are free space). */
	fun occupiedSlots(character: Character): Int = InventoryFill.occupied(character)
}
