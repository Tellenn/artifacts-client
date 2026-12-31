package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.gatheringLevel
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.crew.affinity
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.engine.WorkChunk
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.services.BankErrand
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.InventoryFill
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.NoContentTilesException
import com.tellenn.artifacts.services.ProductionService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Serving the shared [WorkPool]: the chunk-serving half of a gatherer's pass
 * (roadmap #4's consumer side), shared by every role — a gatherer's
 * [ResourceProduction] pass serves the pool before its own spec, and the
 * crafter's fallback serves it after its combat lane
 * ([com.tellenn.artifacts.pilot.jobs.CrafterJob]).
 *
 * A chunk is claimed/locked on start and completed by banking its quantity,
 * lock and progress observable through the pool. The pass is bounded by the
 * chunk's remaining need, not the bag, and delivery is reported from the
 * character's own snapshots ([ChunkDelivery]), never from the shared bank's
 * delta.
 *
 * A chunk whose needed resource has no tiles in the world right now (an
 * event-only resource whose window closed — [DeferredResources]) is never
 * worked to failure: it is deferred — the lock released with its progress
 * kept, the resource remembered — and false returned, so the pass falls
 * through to its other lanes.
 */
@Service
class PoolServe(
	private val movement: MovementService,
	private val production: ProductionService,
	private val craft: CraftService,
	private val costs: MaterialCostEstimator,
	private val bank: BankService,
	private val errand: BankErrand,
	private val pool: WorkPool,
	private val deferred: DeferredResources,
) {

	private val log = LoggerFactory.getLogger(PoolServe::class.java)

	/**
	 * Serve one chunk of the shared pool for [character] with no default spec
	 * of its own: the chunk's own resource is the work. The crafter's fallback
	 * runs it after its combat lane, so any role helps with the pool's
	 * gathering through the same code path as a gatherer's pass.
	 */
	suspend fun servePool(character: Character, objective: PassObjective = PassObjective.NONE): Boolean =
		serveChunk(character, fallback = null, objective)

	/**
	 * Work a pool chunk — the one already locked by this character (a chunk
	 * spans several passes, the lock persists across passes), or the next
	 * OPEN one it can actually gather ([claimable]). [fallback] is the pass's
	 * own spec when it has one: a chunk asking for its product is served by
	 * it.
	 *
	 * No claim-time bank check: the open work already mirrors the
	 * requester's *current* shortfall (reconciled from the bank at queue
	 * time, #4), and the crafter no longer self-gathers what it delegates
	 * — so a covered chunk cannot be claimed in the first place, and a
	 * chunk's supply is bounded by its own quantity.
	 */
	suspend fun serveChunk(character: Character, fallback: ResourceProduction.Spec?, objective: PassObjective): Boolean {
		val chunk = pool.lockedBy(character.name) ?: claimable(character, fallback?.product) ?: return false

		val spec = when {
			fallback != null && chunk.itemCode == fallback.product -> fallback
			else -> costs.resourceDropping(chunk.itemCode)?.let { ResourceProduction.Spec(resource = it.code, skill = it.skill) }
				?: run {
					log.info(
						"{} drops the chunk of {} ×\"{}\" — not a gatherable drop.",
						character.name, chunk.quantity, chunk.itemCode,
					)
					pool.drop(chunk.id)
					return false
				}
		}

		var current = character
		val delivery = ChunkDelivery(pool, chunk)
		delivery.observe(current)
		val carried = InventoryFill.carried(current, chunk.itemCode)
		val remaining = chunk.remaining(carried)
		// gather's quota is a total to hold, carried units included: the chunk's
		// whole need, not the remaining new units.
		val need = (chunk.quantity - chunk.banked).coerceAtLeast(0)

		// A resource the world exposes no tiles for right now can be gathered
		// by no one (an event-only resource whose window closed): defer the
		// chunk — never work it to failure. The lock is released (an
		// interrupted chunk is unclaimed, not orphaned) and the resource is
		// remembered, so this pass falls through to its other work and later
		// passes do not re-claim the same dead chunk.
		if (remaining > 0) {
			deferredResource(chunk.itemCode, crafted = spec.product == chunk.itemCode)?.let { resource ->
				defer(character.name, chunk, resource)
				return false
			}
		}

		log.info(
			"{} works {}'s chunk: {}/{} ×\"{}\" banked, {} left after what it carries.",
			character.name, chunk.requester, chunk.banked, chunk.quantity, chunk.itemCode, remaining,
		)
		objective.say("Je récolte ${chunk.itemCode} pour ${chunk.requester}")

		try {
			if (remaining > 0) {
				current = if (spec.product == chunk.itemCode) {
					serveCrafts(current, chunk.itemCode, remaining, delivery)
				} else {
					val tile = movement.nearestTile(current, contentCode = spec.resource)
					production.gather(current, tile, chunk.itemCode, need, delivery::observe)
				}
			}
		} catch (noTiles: NoContentTilesException) {
			// The resource's tiles vanished between the guard and the gather
			// (the event window just closed): bank whatever this pass already
			// gathered — a full bag must never strand the work — then defer
			// like the guard above.
			current = bankTrip(current, delivery)
			defer(character.name, chunk, noTiles.contentCode)
			return false
		}

		bankTrip(current, delivery)
		return true
	}

	/** Walk to the bank, deposit everything, report the delivery — the end of a serving pass. */
	private suspend fun bankTrip(current: Character, delivery: ChunkDelivery): Character {
		val emptied = errand.banked(current)
		delivery.observe(emptied)
		return emptied
	}

	/**
	 * Serve a chunk of a crafted item: gather the materials of at most
	 * [remaining] crafts, make one batch from the bag, and let [delivery]
	 * report the products as they land.
	 *
	 * The batch is sized so its materials stay under the bag's unload
	 * threshold ([InventoryFill.batchesFitting] on
	 * [InventoryFill.roomBeforeUnload]): a mid-gather bank trip would deposit
	 * materials the craft then lacks. When the bag leaves no room for one
	 * craft, the pass banks and ends; the next pass starts on an empty bag.
	 * Surplus materials are banked by the caller.
	 */
	private suspend fun serveCrafts(
		character: Character,
		product: String,
		remaining: Int,
		delivery: ChunkDelivery,
	): Character {
		val recipe = craft.recipe(product)
		val perCraft = recipe.items.sumOf { it.quantity }
		check(perCraft > 0) { "\"$product\" lists no materials — its chunk cannot be sized." }
		val crafts = minOf(
			remaining,
			InventoryFill.batchesFitting(InventoryFill.roomBeforeUnload(character), perCraft),
		)
		if (crafts <= 0) return character

		var current = character
		for (material in craft.materials(recipe, crafts)) {
			val resource = checkNotNull(costs.resourceDropping(material.code)) {
				"\"$product\" needs \"${material.code}\" but no resource drops it."
			}
			val tile = movement.nearestTile(current, contentCode = resource.code)
			current = production.gather(current, tile, material.code, material.quantity, delivery::observe)
		}
		val craftable = recipe.items.minOf { InventoryFill.carried(current, it.code) / it.quantity }
		val batch = minOf(crafts, craftable)
		if (batch > 0) {
			current = movement.moveToNearest(current, MapContentType.WORKSHOP, craft.workshopCode(recipe))
			current = craft.craft(current, product, batch)
			delivery.observe(current)
		}
		return current
	}

	/**
	 * The next OPEN chunk this character can serve, claimed atomically by id.
	 * The pool is shared: any gatherer may take any chunk its skill level
	 * covers, but it tries its role's own trade first ([affinity]) and only
	 * then the others, pool order as tie-break. A chunk an earlier claim lost
	 * to another character is skipped, not fatal. An unservable chunk stays
	 * OPEN for its 30-minute expiry: dropping it would just make the
	 * requester re-queue the same need.
	 */
	private suspend fun claimable(character: Character, ownProduct: String?): WorkChunk? {
		val role = CharacterRoster.byName(character.name)?.role
		val candidates = pool.queue().mapNotNull { chunk ->
			if (chunk.state != ChunkState.OPEN) return@mapNotNull null
			serveRank(character, ownProduct, chunk, role)?.let { chunk to it }
		}
		for ((chunk, _) in candidates.sortedBy { it.second }) {
			pool.claim(character.name, chunk.id)?.let { return it }
		}
		return null
	}

	/**
	 * How much [character] wants to serve [chunk]: null when it cannot serve
	 * it at all (its skill level is short, the item is a monster drop the
	 * fighter supplies, or a needed resource has no tiles in the world right
	 * now), otherwise the rank [affinity] gives the chunk's kind (0 = the
	 * role's own trade).
	 */
	private suspend fun serveRank(character: Character, ownProduct: String?, chunk: WorkChunk, role: CharacterRole?): Int? {
		if (chunk.itemCode == ownProduct) {
			// The character's own crafted product: claimable unless one of its
			// recipe's resources is deferred — claiming it would just release
			// it again every pass.
			deferredResource(chunk.itemCode, crafted = true)?.let { resource ->
				log.info(
					"{} leaves {} ×\"{}\" open: resource \"{}\" has no tiles in the world.",
					character.name, chunk.quantity, chunk.itemCode, resource,
				)
				return null
			}
			return 0
		}
		val resource = costs.resourceDropping(chunk.itemCode) ?: return null
		if (deferred.isDeferred(resource.code)) {
			log.info(
				"{} leaves {} ×\"{}\" open: resource \"{}\" has no tiles in the world.",
				character.name, chunk.quantity, chunk.itemCode, resource.code,
			)
			return null
		}
		val level = character.gatheringLevel(resource.skill)
		if (level < resource.level) {
			log.info(
				"{} leaves {} ×\"{}\" open: needs {} {} (has {}).",
				character.name, chunk.quantity, chunk.itemCode,
				resource.skill.name.lowercase(), resource.level, level,
			)
			return null
		}
		return role?.affinity(resource.skill) ?: 1
	}

	/**
	 * Release [chunk] for [characterName] — progress kept, the chunk stays
	 * OPEN for its expiry (an interrupted chunk is unclaimed, not orphaned) —
	 * and remember [resource] as tile-less so later passes do not re-claim
	 * work that needs it, until an event window reopens it or the process
	 * restarts.
	 */
	private fun defer(characterName: String, chunk: WorkChunk, resource: String?) {
		resource?.let { deferred.defer(it) }
		log.info(
			"{} releases the chunk of {} ×\"{}\": resource \"{}\" has no tiles in the world (event resource gone?) — deferring.",
			characterName, chunk.quantity, chunk.itemCode, resource,
		)
		pool.release(chunk.id)
	}

	/**
	 * The deferred resource a chunk of [itemCode] needs — a code the world
	 * currently exposes no tiles for ([DeferredResources]) — or null when
	 * the chunk is servable. A crafted product ([crafted]) needs any of its
	 * recipe materials' resources; a raw item its own dropper. Free while
	 * nothing is deferred: the recipe lookup never runs.
	 */
	private suspend fun deferredResource(itemCode: String, crafted: Boolean): String? {
		if (deferred.isEmpty()) return null
		val needed = if (crafted) {
			recipeResources(itemCode)
		} else {
			listOfNotNull(costs.resourceDropping(itemCode)?.code)
		}
		return deferred.deferredAmong(needed)
	}

	/** The resource codes dropping the materials of [product]'s recipe — what gathering a crafted product needs. */
	private suspend fun recipeResources(product: String): List<String> =
		craft.recipe(product).items.mapNotNull { costs.resourceDropping(it.code)?.code }
}