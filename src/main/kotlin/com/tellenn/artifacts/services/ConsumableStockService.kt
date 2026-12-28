package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.craftLevel
import com.tellenn.artifacts.api.model.character.gatheringLevel
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.world.WorldGraphProvider
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

/** The outcome of one potion-stock restock attempt: what was planned and whether the brew landed. */
data class PotionRestock(
	val code: String,
	val kind: PotionKind,
	val stock: Int,
	val target: Int,
	val quantity: Int,
	val brewed: Boolean,
)

/**
 * Keeps a character's consumable stock up from the shared bank:
 *
 * - **teleport potions are travel stock** ([TravelStock]) — a deposit keeps
 *   up to two of each kind and every bank visit tops them back up (see
 *   [BankService]), so movement (#14) always has a potion to weigh;
 * - **food is fight stock** (§22 consumes it when recovering) - a fighter on
 *   a fighting task takes the bank's best food before walking to the monster,
 *   when it carries none;
 * - **potions are the alchemist's reserve** (roadmap #21) - the bank keeps
 *   every kind at its target, and a kind under half is brewed back up. Food
 *   has no reserve here: the alchemist cooks what the bank offers. A kind
 *   whose materials the crew cannot supply at all is never planned (see
 *   [restockPotions]' servability gate): a restock nobody can serve would
 *   only queue work that idles the crew.
 *
 * **High-level: it never calls the game action API itself** — only
 * [BankService] (deposit/withdraw, bank reads), [MovementService] (the bank
 * trip) and, for brewing, the [MaterialCrafter] passed by the caller. The bank
 * is the hand-off, like everywhere else.
 */
@Service
class ConsumableStockService(
	private val bank: BankService,
	private val movement: MovementService,
	private val catalog: ConsumableCatalog,
	private val costs: MaterialCostEstimator,
	private val world: WorldGraphProvider,
	private val craft: CraftService,
) {

	private val log = LoggerFactory.getLogger(ConsumableStockService::class.java)

	/**
	 * Kinds mid-restock (code → consecutive failed brews): once a kind drops
	 * under half, it keeps being brewed until its target, not just until the
	 * first batch pushes it back over half. In memory only (a restart resumes
	 * from the half trigger); a kind that cannot be brewed
	 * [MAX_RESTOCK_MISSES] times in a row is released so it never starves the
	 * others.
	 */
	private val restockingPotions = ConcurrentHashMap<String, Int>()

	/**
	 * Bank the bag while keeping the travel stock: [BankService.depositAll]
	 * keeps up to two teleport potions of each kind and tops them back up to
	 * [TravelStock.PER_KIND] from the bank (bank stock and free bag units
	 * allowing). Kept as the named intent of the task-completion path.
	 * Returns the post-withdraw character, parked at the bank.
	 */
	suspend fun bankAndRestockTeleports(character: Character, depositGold: Boolean = true): Character =
		bank.depositAll(character, depositGold)

	/**
	 * Take food for a fighting task: when the character carries no food it can
	 * use, one stack of the bank's highest-heal usable food (up to
	 * [FOOD_TARGET] units). Walks to the nearest bank only when the bank
	 * actually has usable food. Returns the
	 * post-withdraw character (the snapshot untouched when there is nothing to
	 * take).
	 *
	 * Usability is checked here, at the withdrawal: a food above the fighter's
	 * level would only be refused by the game (496) when eaten between fights.
	 */
	suspend fun provisionFood(character: Character): Character {
		val food = catalog.food()
		if (food.isEmpty()) return character
		val usable = food.filterValues { conditionsMet(character, it.item.conditions) != false }
		if (character.inventory.any { it.isOccupied && it.code in usable }) return character
		if (InventoryFill.freeSlots(character) <= 0) return character
		val banked = bank.contents()
		val best = usable.values
			.filter { (banked[it.item.code] ?: 0) > 0 }
			.maxByOrNull { it.heal }
			?: return character
		val quantity = minOf(FOOD_TARGET, banked.getValue(best.item.code))
		val atBank = movement.moveToNearest(character, MapContentType.BANK)
		return bank.withdraw(atBank, listOf(SimpleItem(best.item.code, quantity)))
	}

	/**
	 * One potion-stock pass (roadmap #21): when a craftable potion is under
	 * its target and either under half or mid-restock, brew the most depleted
	 * kind through [brewer] (the crafter's material ladder: bank first,
	 * delegate what the crew produces, gather or buy the rest). At most
	 * [MAX_CRAFTS_PER_PASS] are brewed, further bounded by what the bank can
	 * pay right now; with no material in the bank the full batch is requested
	 * so the ladder acquires it ahead.
	 *
	 * **Servability gate:** a kind is only planned when [crew] can supply the
	 * potion's material closure — every material either banked (the bank pays
	 * for at least one craft), gatherable (a crew member's gathering level
	 * covers its resource AND the local world graph exposes a live tile of
	 * it), craftable from servable sub-materials (one level deep), or a
	 * monster drop (the fighter's combat-chunk lane). A gated-out kind is
	 * logged and never attempted, so it enters no hysteresis and queues no
	 * work; with every kind gated out this returns null and the caller falls
	 * through to its other duties.
	 *
	 * Returns the attempt, or null when nothing needs restocking. The product
	 * is banked by the brewer, so the next pass sees the new stock.
	 */
	suspend fun restockPotions(character: Character, crew: List<Character>, brewer: MaterialCrafter): PotionRestock? {
		val potions = catalog.potions()
		if (potions.isEmpty()) return null
		val stock = bank.contents()
		val servability = Servability(crew, stock)
		// The planner's canAcquire is a plain predicate, so the catalog reads
		// of the gate are resolved here, once per craftable kind.
		val blockers = HashMap<String, String?>()
		for (potion in potions.values) {
			if (!craftable(character, potion.item)) continue
			blockers[potion.item.code] = potion.item.craft?.let { servability.blocker(it) }
		}
		val need = PotionStockPlanner.next(
			stock,
			potions,
			{ code -> craftable(character, potions.getValue(code).item) },
			restockingPotions.keys,
		) { candidate ->
			val blocker = blockers[candidate.code]
			if (blocker == null) return@next true
			log.info(
				"{}: \"{}\" stock {}/{} is {} half but {} — skipped.",
				character.name, candidate.code, candidate.stock, candidate.target,
				if (candidate.stock * 2 < candidate.target) "under" else "being refilled past",
				blocker,
			)
			false
		} ?: return null

		val covered = need.potion.item.craft?.items
			?.minOfOrNull { (stock[it.code] ?: 0) / it.quantity } ?: 1
		val quantity = when {
			covered <= 0 -> minOf(need.missing, MAX_CRAFTS_PER_PASS)
			else -> minOf(need.missing, MAX_CRAFTS_PER_PASS, covered)
		}
		val after = brewer.craft(character, need.code, quantity)
		updateRestocking(restockingPotions, need.code, need.stock, need.target, quantity, after != null)
		log.info(
			"{}: \"{}\" stock {}/{} is {} half — brewing {} ({}).",
			character.name, need.code, need.stock, need.target,
			if (need.stock * 2 < need.target) "under" else "being refilled past",
			quantity, if (after != null) "banked" else "materials pending",
		)
		return PotionRestock(need.code, need.kind, need.stock, need.target, quantity, brewed = after != null)
	}

	/**
	 * The servability gate of one restock pass: whether the crew can supply a
	 * potion's material closure, and the first blocking material when it
	 * cannot. Per-code facts (the resource that drops a material, its recipe,
	 * its monster drops, the tiles that host it) are resolved once per pass
	 * through the shared catalog seams; the world scan is in-memory only.
	 */
	private inner class Servability(private val crew: List<Character>, private val stock: Map<String, Int>) {

		/** The resource dropping each material, resolved once (null = none). */
		private val resources = mutableMapOf<String, Resource?>()

		/** Whether the world graph exposes a tile hosting each resource code. */
		private val tiles = mutableMapOf<String, Boolean>()

		/** The craft recipe of each material, resolved once (null = none). */
		private val recipes = mutableMapOf<String, Craft?>()

		/** Which materials some monster drops, resolved once. */
		private val monsterDrops = mutableMapOf<String, Boolean>()

		/**
		 * The first material of [recipe] the crew cannot serve, with the
		 * reason, or null when the whole recipe is servable.
		 */
		suspend fun blocker(recipe: Craft): String? =
			recipe.items.firstNotNullOfOrNull { material ->
				unservable(material, allowCraft = true)?.let { reason -> "\"${material.code}\" $reason" }
			}

		/**
		 * Why the crew cannot serve [material] right now, null when it can:
		 *
		 *  1. the bank pays for at least one craft of it (banked units ≥ its
		 *     per-craft quantity);
		 *  2. a crew member's gathering level covers the resource that drops
		 *     it, on a tile the local world graph exposes — a level-covered
		 *     event resource with no live tiles is NOT servable;
		 *  3. with [allowCraft], a crew member's craft level covers its
		 *     recipe, whose own materials are all servable one level down
		 *     (bank, gatherable or monster drop — deeper chains stay the
		 *     ladder's business, which refines them from the bank);
		 *  4. a monster drops it — the fighter's combat-chunk lane supplies it.
		 */
		private suspend fun unservable(material: SimpleItem, allowCraft: Boolean): String? {
			val code = material.code

			// 1. The bank pays for at least one craft of this material.
			if ((stock[code] ?: 0) >= material.quantity) return null

			// 2. A crew gatherer covers the resource that drops it, on a live tile.
			val resource = resourceOf(code)
			var bestGatherers = 0
			if (resource != null) {
				bestGatherers = crew.maxOfOrNull { it.gatheringLevel(resource.skill) } ?: 0
				if (bestGatherers >= resource.level && hasTile(resource.code)) return null
			}

			// 3. A crew crafter covers its recipe, from servable sub-materials.
			val recipe = if (allowCraft) recipeOf(code) else null
			val craftSkill = recipe?.skill
			var craftSubBlocker: String? = null
			if (recipe != null && craftSkill != null &&
				(crew.maxOfOrNull { it.craftLevel(craftSkill) } ?: 0) >= (recipe.level ?: 0)
			) {
				val sub = recipe.items.firstNotNullOfOrNull { subMaterial ->
					unservable(subMaterial, allowCraft = false)?.let { reason -> "\"${subMaterial.code}\" $reason" }
				}
				if (sub == null) return null
				craftSubBlocker = sub
			}

			// 4. A monster drops it — the fighter's combat-chunk lane supplies it.
			if (droppedByMonster(code)) return null

			// Nothing serves it: say which source came closest, and why it failed.
			return when {
				resource != null && bestGatherers < resource.level ->
					"needs ${resource.skill.name.lowercase()} ${resource.level} " +
						"(best crew $bestGatherers) and the bank cannot pay"

				resource != null ->
					"has no \"${resource.code}\" tile in the world right now and the bank cannot pay"

				craftSubBlocker != null -> "is craftable but $craftSubBlocker"

				craftSkill != null ->
					"needs ${craftSkill.name.lowercase()} ${recipe?.level ?: 0} to craft " +
						"(best crew ${crew.maxOfOrNull { it.craftLevel(craftSkill) } ?: 0}) and the bank cannot pay"

				allowCraft ->
					"is neither banked, gatherable by the crew, craftable at its levels nor dropped by a monster"

				else -> "is neither banked, gatherable by the crew nor dropped by a monster"
			}
		}

		private suspend fun resourceOf(code: String): Resource? {
			if (code !in resources) resources[code] = costs.resourceDropping(code)
			return resources[code]
		}

		/** The in-memory world scan — never a game API call (see [MovementService]). */
		private suspend fun hasTile(contentCode: String): Boolean =
			tiles.getOrPut(contentCode) {
				world.world().tilesById.values.any { it.interactions.content?.code == contentCode }
			}

		private suspend fun recipeOf(code: String): Craft? {
			if (code !in recipes) recipes[code] = runCatching { craft.recipe(code) }.getOrNull()
			return recipes[code]
		}

		private suspend fun droppedByMonster(code: String): Boolean =
			monsterDrops.getOrPut(code) { costs.droppedByMonster(code) }
	}

	/**
	 * The hysteresis bookkeeping after one brew attempt: a landed batch
	 * that misses the target keeps the kind in [tracker]; a failed one counts
	 * a miss and releases the kind after [MAX_RESTOCK_MISSES] so the others
	 * get their turn.
	 */
	private fun updateRestocking(
		tracker: MutableMap<String, Int>,
		code: String,
		stock: Int,
		target: Int,
		quantity: Int,
		crafted: Boolean,
	) {
		if (!crafted) {
			val misses = (tracker[code] ?: 0) + 1
			if (misses >= MAX_RESTOCK_MISSES) tracker.remove(code) else tracker[code] = misses
			return
		}
		if (stock + quantity >= target) tracker.remove(code) else tracker[code] = 0
	}

	/** Whether the character's own levels can craft [item] (recipe known, skill level met). */
	private fun craftable(character: Character, item: Item): Boolean {
		val recipe = item.craft ?: return false
		val level = when (recipe.skill) {
			CraftSkill.ALCHEMY -> character.alchemyLevel
			CraftSkill.COOKING -> character.cookingLevel
			else -> return false
		}
		return level >= (recipe.level ?: 0)
	}

	companion object {
		/** Units of the best food taken for one fighting task. */
		const val FOOD_TARGET = 10

		/**
		 * Potion units one restock pass brews at most: a bounded withdraw and
		 * pass length, the next pass continues toward the target.
		 */
		const val MAX_CRAFTS_PER_PASS = 20

		/**
		 * Consecutive failed brews after which a kind mid-restock is released:
		 * materials pending is a wait, but a kind that can never brew must not
		 * keep the alchemist from the others.
		 */
		const val MAX_RESTOCK_MISSES = 3
	}
}
