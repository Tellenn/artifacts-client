package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.engine.WorkChunk
import com.tellenn.artifacts.services.InventoryFill

/**
 * Reports one served work chunk's delivery from the serving character's own
 * snapshots.
 *
 * A bank delta (`contents after - before`) is not attributable: the bank is
 * shared, so another character withdrawing the same item mid-pass can cancel
 * it and leave the chunk at `0/N` while its gatherer delivers. The character's
 * own inventory cannot be changed by anyone else: when its carried units of
 * the chunk's item drop, this character just deposited that many.
 *
 * It also keeps the chunk's display-only `carried` field current, so the
 * report shows `min(quantity, banked + carried)` live instead of a stale
 * `banked/quantity`. The reported units are clamped to the need: the chunk's
 * `banked` never exceeds its quantity.
 */
class ChunkDelivery(
	private val bus: InterCharacterBus,
	chunk: WorkChunk,
) {

	private val chunkId = chunk.id
	private val itemCode = chunk.itemCode
	private val need = chunk.quantity - chunk.banked
	private var reported = 0
	private var lastCarried = 0

	/** Observe one post-action snapshot of the serving character. */
	fun observe(character: Character) {
		val now = InventoryFill.carried(character, itemCode)
		if (now < lastCarried) {
			val units = minOf(lastCarried - now, need - reported)
			if (units > 0) {
				bus.banked(chunkId, units)
				reported += units
			}
		}
		lastCarried = now
		bus.carried(chunkId, now)
	}
}
