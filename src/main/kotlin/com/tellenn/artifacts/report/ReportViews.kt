package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.pilot.CharacterRole

/**
 * The report API's view objects (roadmap #6) — exactly what the front-end
 * sees, one DTO per endpoint concern, deliberately decoupled from the
 * domain models. GET-only: Jackson serializes them, nothing deserializes.
 */

/** `GET /report/status` — the crew and its loops: who runs, who idles. */
data class CrewStatus(
	val characters: List<LoopStatus>,
)

/** One crew member's loop state. */
data class LoopStatus(
	val name: String,
	/** The roster role, e.g. "MINER". */
	val role: String,
	val loopRunning: Boolean,
)

/** `GET /report/queue` — the shared work queue (#4): chunks, locks and progress. */
data class WorkChunkView(
	val id: Long,
	/** The gatherer that banks this chunk. */
	val recipient: String,
	val requester: String,
	val itemCode: String,
	val quantity: Int,
	/** Units the claimer banked so far — live progress. */
	val banked: Int,
	/** "OPEN" or "LOCKED". */
	val state: String,
	/** The lock: the gatherer working this chunk, null while open. */
	val claimedBy: String?,
)

/** `GET /report/characters` — one crew member's live data (a fresh game read). */
data class CharacterStatus(
	val name: String,
	val role: String,
	val level: Int,
	val hp: Int,
	val maxHp: Int,
	val x: Int,
	val y: Int,
	val layer: String,
	val gold: Int,
	val wisdom: Int,
	val task: String,
	val taskType: String,
	val taskProgress: Int,
	val taskTotal: Int,
	val inventory: List<InventorySlotView>,
	/** The character's gathering and crafting skill levels, by wire name. */
	val skills: Map<String, Int>,
) {
	companion object {
		/** The view of one live [character] playing [role]. */
		fun from(role: CharacterRole, character: Character) = CharacterStatus(
			name = character.name,
			role = role.name,
			level = character.level,
			hp = character.hp,
			maxHp = character.maxHp,
			x = character.x,
			y = character.y,
			layer = character.layer.name,
			gold = character.gold,
			wisdom = character.wisdom,
			task = character.task,
			taskType = character.taskType,
			taskProgress = character.taskProgress,
			taskTotal = character.taskTotal,
			inventory = character.inventory.map { InventorySlotView(it.slot, it.code, it.quantity) },
			skills = mapOf(
				"mining" to character.miningLevel,
				"woodcutting" to character.woodcuttingLevel,
				"fishing" to character.fishingLevel,
				"alchemy" to character.alchemyLevel,
				"weaponcrafting" to character.weaponcraftingLevel,
				"gearcrafting" to character.gearcraftingLevel,
				"jewelrycrafting" to character.jewelrycraftingLevel,
				"cooking" to character.cookingLevel,
			),
		)
	}
}

/** One occupied inventory slot. */
data class InventorySlotView(
	val slot: Int,
	val code: String,
	val quantity: Int,
)

/** `GET /report/bank` — one stack in the shared bank. */
data class BankItemView(
	val code: String,
	val quantity: Int,
)
