package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.TaskGearService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The starter activity a gatherer role runs: work a chunk of the shared
 * material queue if one is live for this character (#4 — the bus; a chunk
 * is claimed/locked on start and completed by banking its quantity, the
 * lock and progress observable), otherwise the default [Spec]. Either way
 * the pass is: dress for the task (the bank's best wisdom gear — gathering
 * XP scales with wisdom), find the nearest tile hosting the resource, then
 * one [ProductionService] pass there — gather until the bag is full, craft
 * the product if any (auto-sized to the bag), store everything at the bank.
 * High-level by construction: it only touches the fetch API for fresh
 * character data and the low-level services.
 */
@Service
class ResourceProduction(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val production: ProductionService,
	private val taskGear: TaskGearService,
	private val costs: MaterialCostEstimator,
	private val bus: InterCharacterBus,
	private val bank: BankService,
) {

	private val log = LoggerFactory.getLogger(ResourceProduction::class.java)

	/** What a [ResourceProduction] pass works on. */
	data class Spec(
		/** The tile content code of the resource, e.g. "copper_rocks". */
		val resource: String,
		/**
		 * The item to craft from what gathering yields, if any — the craft
		 * quantity auto-sizes to the bag. Null = gather and bank only.
		 */
		val product: String? = null,
	)

	/** One pass for the character [name] on [spec], or on a work chunk; ends banked either way. */
	suspend fun pass(name: String, spec: Spec) {
		var current = gameApi.docs.characters.get(name)
		current = taskGear.equipWisdomGear(current)
		if (serveChunk(current, spec)) return
		val tile = movement.nearestTile(current, contentCode = spec.resource)
		production.work(current, tile, spec.product?.let { ProductionService.CraftSpec(it) })
	}

	/**
	 * Work the character's chunk — the locked one (a chunk spans several
	 * bag-passes, the lock persists across passes), or the next OPEN one
	 * (the claim is the lock, observable on the bus). One pass banks one
	 * bag; the banked units count toward the chunk and complete it. An
	 * unservable chunk is dropped, logged, and answered with the default
	 * pass.
	 *
	 * No claim-time bank check: the open work already mirrors the
	 * requester's *current* shortfall (reconciled from the bank at queue
	 * time, #4), and the crafter no longer self-gathers what it delegates
	 * — so a covered chunk cannot be claimed in the first place, and a
	 * chunk's supply is bounded by its own quantity.
	 */
	private suspend fun serveChunk(character: Character, fallback: Spec): Boolean {
		val chunk = bus.lockedBy(character.name) ?: bus.claim(character.name) ?: return false

		val spec = when {
			chunk.itemCode == fallback.product -> fallback
			else -> costs.resourceDropping(chunk.itemCode)?.let { Spec(resource = it.code) }
				?: run {
					log.info(
						"{} drops the chunk of {} ×\"{}\" — not a gatherable drop.",
						character.name, chunk.quantity, chunk.itemCode,
					)
					bus.drop(chunk.id)
					return false
				}
		}

		log.info(
			"{} works {}'s chunk: {}/{} ×\"{}\" banked — this pass banks one bag.",
			character.name, chunk.requester, chunk.banked, chunk.quantity, chunk.itemCode,
		)
		val before = bank.contents()[chunk.itemCode] ?: 0
		val tile = movement.nearestTile(character, contentCode = spec.resource)
		production.work(character, tile, spec.product?.let { ProductionService.CraftSpec(it) })
		val banked = (bank.contents()[chunk.itemCode] ?: 0) - before
		if (banked > 0) bus.banked(chunk.id, banked)
		return true
	}
}

