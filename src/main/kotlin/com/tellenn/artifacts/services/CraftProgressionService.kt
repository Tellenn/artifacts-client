package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.gatheringLevel
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.pilot.CharacterRole
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

/**
 * The material ladder as a narrow seam: craft [quantity] of [itemCode] for
 * [character], or null when the materials cannot be acquired this pass.
 * [CraftProgressionService] is the production implementation; the potion
 * stock (roadmap #21) reuses it so brewing never re-implements acquisition.
 */
fun interface MaterialCrafter {
	suspend fun craft(character: Character, itemCode: String, quantity: Int): Character?
}

/**
 * The crafter's progression cycle (roadmap #3, Renoir): he is the one that
 * unlocks the crew's progression, so his passes go, in order:
 *
 *  0. **Bank cleanup** ([recycleObsoleteGear]) — the equipment banked far
 *     below his craft level (the lowest of the three skills) is recycled, its
 *     materials banked: the stock and the grind then start from a clean
 *     cupboard. A piece whose recipe chain cost a task-only material is
 *     never recycled (the owner's doctrine: it is equipment, not scrap);
 *  1. **Gear (part 1)** — the crew's current-tier gear needs
 *     ([CraftPlanner.gearNeeds]), weapons first then highest level first:
 *     withdraw materials from the bank, craft at the workshop, bank the
 *     product — the crew equipping from the bank is a later feature;
 *  2. **Grind (part 2)** — the cheapest-in-time recipe
 *     ([CraftPlanner.grindChoices]): craft from banked stock and recycle
 *     each crafted item so its materials come back (#16), up to
 *     [GRIND_CYCLES] crafts, then top up once by self-gathering (also
 *     recycled), then the pass ends. At most [GRIND_ATTEMPTS] recipes are
 *     tried (next-cheapest) when materials cannot be acquired at all.
 *
 * Material shortfalls are **delegated to the crew in chunks** (#4, the
 * bus): a delegatable shortfall is queued — the open chunks always mirror
 * the current need, a gatherer locks one chunk at a time — and the craft
 * waits for the bank. Materials nobody gathers (fishing, for now) keep the
 * self-gathering fallback, and materials nobody produces at all are bought
 * from an NPC merchant when one sells them (#11) — grinding the merchant's
 * currency first when it is a gatherable item.
 *
 * **High-level: it never calls the game action API itself**, only the
 * low-level services ([MovementService], [BankService], [GatheringService])
 * plus [ProductionService.craftFromBank] and the [CraftPlanner].
 */
@Service
class CraftProgressionService(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val craft: CraftService,
	private val gathering: GatheringService,
	private val production: ProductionService,
	private val recycling: RecyclingService,
	private val planner: CraftPlanner,
	private val costs: MaterialCostEstimator,
	private val bus: InterCharacterBus,
	private val merchant: MerchantService,
) : MaterialCrafter {

	private val log = LoggerFactory.getLogger(CraftProgressionService::class.java)

	/**
	 * Materials abandoned for this process: a merchant price the bank could
	 * not pay. Crafts needing one are dropped without a retry — chasing money
	 * we don't have every pass is pointless; a restart re-evaluates them.
	 */
	private val abandonedMaterials: MutableSet<String> = ConcurrentHashMap.newKeySet()

	/** One complete crafter pass; returns the post-bank character and whether the pass did any work. */
	suspend fun work(crafter: Character, crew: List<Character>): CraftPassOutcome {
		val supplied = expandBankWhenNearlyFull(crafter)
		val cleared = recycleObsoleteGear(supplied)
		val geared = craftGearNeeds(cleared.character, crew)
		val ground = grind(geared.character)
		return CraftPassOutcome(
			ground.character,
			cleared.worked || geared.worked || ground.worked,
			geared.bossOnlyNeeds,
			pendingMaterials(crafter.name),
		)
	}

	/**
	 * The outcome of one crafter pass: the character, whether the pass actually
	 * did something (a craft or a recycle), the gear needs that are **not
	 * craftable at all** (no recipe, or the crafter's skill is too low) — the
	 * boss trigger's input — and the items the crew still owes the crafter
	 * (live pool chunks), i.e. what a craft is waiting on.
	 */
	data class CraftPassOutcome(
		val character: Character,
		val worked: Boolean,
		val bossOnlyNeeds: List<String> = emptyList(),
		val pendingMaterials: Set<String> = emptySet(),
	)

	/** The item codes still pending in the shared pool on behalf of [requester]. */
	private fun pendingMaterials(requester: String): Set<String> =
		bus.queue().filter { it.requester == requester }.map { it.itemCode }.toSet()

	/** A pass step's result: the character, whether that step did any work, and uncraftable needs. */
	private data class Step(
		val character: Character,
		val worked: Boolean,
		val bossOnlyNeeds: List<String> = emptyList(),
	)

	/**
	 * Craft [quantity] of [itemCode] with the same material strategy as a gear
	 * need (bank first, delegate what the crew produces, gather or merchant-buy
	 * the rest). Null when the materials cannot be acquired this pass. The
	 * achievement worker (#15) reuses it so an objective never re-implements
	 * the acquisition ladder.
	 */
	override suspend fun craft(character: Character, itemCode: String, quantity: Int): Character? =
		craftWithMaterials(character, itemCode, quantity, allowGather = true)

	/**
	 * Loop start (before part 0): keep the bank from filling up. When fewer
	 * than [BANK_FREE_SLOTS] bank slots are free and the bank's gold can pay
	 * the next expansion, the price is withdrawn and the expansion bought
	 * (20 more slots). Never counts as the pass's work: the rest of the loop
	 * still runs. Returns the post-purchase character, or [crafter] untouched.
	 */
	private suspend fun expandBankWhenNearlyFull(crafter: Character): Character {
		val shape = bank.shape()
		val occupied = bank.contents().values.count { it > 0 }
		val free = shape.slots - occupied
		if (free >= BANK_FREE_SLOTS) return crafter
		val gold = bank.gold()
		if (gold < shape.nextExpansionCost) {
			log.info(
				"{}: the bank has {} free slot(s) but {} gold < {} for the next expansion — skipping.",
				crafter.name, free, gold, shape.nextExpansionCost,
			)
			return crafter
		}
		log.info(
			"{}: the bank has {} free slot(s) — buying an expansion for {} gold.",
			crafter.name, free, shape.nextExpansionCost,
		)
		val atBank = movement.moveToNearest(crafter, MapContentType.BANK)
		return bank.buyExpansion(atBank, shape.nextExpansionCost)
	}

	/**
	 * Part 0 (loop start): recycle the bank's obsolete equipment.
	 *
	 * The yardstick is the crafter's **craft level** — the lowest of weapon,
	 * gear and jewelry crafting, the same bottleneck [CraftingBenchmark]
	 * watches. A banked piece more than [OBSOLETE_GAP] levels below it can no
	 * longer be worn usefully, so up to [MAX_GEAR_RECYCLES] units per pass are
	 * recycled (lowest level first) at the workshop of their craft skill and
	 * their materials banked. Only crafted, recyclable equipment qualifies:
	 * the recipe is what gives the workshop and the recovered materials.
	 *
	 * **Never a piece whose recipe chain cost a task-only material** (the
	 * owner's doctrine, 2026-12): it was paid for in task coins and is
	 * equipment for the crew, so recycling it would burn the rarest currency
	 * we hold — such pieces are kept whatever their level (see
	 * [CraftPlanner.requiresRareMaterial]).
	 */
	private suspend fun recycleObsoleteGear(crafter: Character): Step {
		val craftLevel = minOf(
			crafter.weaponcraftingLevel,
			crafter.gearcraftingLevel,
			crafter.jewelrycraftingLevel,
		)
		val threshold = craftLevel - OBSOLETE_GAP
		if (threshold <= 0) return Step(crafter, false)
		val stock = bank.contents()
		val candidates = stock.entries
			.filter { it.value > 0 }
			.mapNotNull { (code, _) -> catalogItem(code) }
			.filter { item ->
				item.recyclable &&
					item.type in GEAR_TYPES &&
					item.level < threshold &&
					item.craft?.skill?.let { it in CRAFTER_SKILLS } == true &&
					!planner.requiresRareMaterial(item)
			}
			.sortedWith(compareBy({ it.level }, { it.code }))

		var current = crafter
		var worked = false
		var budget = MAX_GEAR_RECYCLES
		for (item in candidates) {
			if (budget <= 0) break
			// One code at a time, clamped to both the pass budget and the bag.
			val quantity = minOf(stock[item.code] ?: 0, budget, InventoryFill.freeSlots(current))
			if (quantity <= 0) continue
			val recipe = item.craft ?: continue
			log.info(
				"{} recycles obsolete {} ×{} (level {} vs craft level {}).",
				current.name, item.code, quantity, item.level, craftLevel,
			)
			current = recycleAtWorkshop(current, item.code, quantity, recipe)
			budget -= quantity
			worked = true
		}
		return Step(current, worked)
	}

	/**
	 * Withdraw [quantity] of [code] plus the enhanced-recycling gold (when the
	 * bank can pay it), recycle it at its skill's workshop, bank the materials.
	 */
	private suspend fun recycleAtWorkshop(character: Character, code: String, quantity: Int, recipe: Craft): Character {
		var current = movement.moveToNearest(character, MapContentType.BANK)
		current = bank.withdraw(current, listOf(SimpleItem(code, quantity)))
		val plan = recycling.plan(current, code, quantity, bankGold = bank.gold())
		plan?.goldForEnhanced?.let { current = bank.withdrawGold(current, it) }
		current = movement.moveToNearest(current, MapContentType.WORKSHOP, craft.workshopCode(recipe))
		current = recycling.recycle(current, code, quantity, enhanced = plan?.enhanced ?: false)
		current = movement.moveToNearest(current, MapContentType.BANK)
		return bank.depositAll(current)
	}

	/** One catalog entry by code, or null when the catalog does not know it. */
	private suspend fun catalogItem(code: String): Item? = try {
		gameApi.docs.items.get(code)
	} catch (e: CancellationException) {
		throw e
	} catch (e: Exception) {
		log.warn("Could not read the catalog entry of \"{}\" while cleaning the gear bank: {}", code, e.message)
		null
	}

	/**
	 * Part 1: fill the bank's gear stock ([CraftPlanner.gearNeeds]) with at
	 * most [MAX_GEAR_CRAFTS] pieces per pass, ordinary recipes before
	 * task-material ones (of which at most one is made), weapons first then
	 * highest level first. Unacquirable ones are skipped loudly; a need the
	 * crafter's skill cannot make at all feeds the boss trigger.
	 */
	private suspend fun craftGearNeeds(crafter: Character, crew: List<Character>): Step {
		var current = crafter
		var worked = false
		val bossOnly = mutableListOf<String>()
		val stock = bank.contents()
		var attempts = 0
		var plainCrafts = 0
		var rareCrafts = 0
		for (demand in planner.gearNeeds(current, crew, stock)) {
			if (attempts >= MAX_GEAR_ATTEMPTS) break
			if (demand.rare) {
				if (rareCrafts >= MAX_RARE_CRAFTS) continue
			} else if (plainCrafts >= MAX_GEAR_CRAFTS) continue
			attempts++
			val crafted = craftWithMaterials(current, demand.code, demand.quantity, allowGather = true)
			if (crafted != null) {
				current = crafted
				worked = true
				if (demand.rare) rareCrafts++ else plainCrafts++
				log.info("{} crafted {} ×{} (level {}) for the bank stock.", current.name, demand.code, demand.quantity, demand.level)
			} else {
				log.info(
					"{}: cannot acquire the materials for \"{}\" — skipped this pass.",
					current.name, demand.code,
				)
				// Materials pending is a wait; no craftable path at all is a boss hunt.
				if (!current.canCraft(demand.code)) bossOnly += demand.code
			}
		}
		return Step(current, worked, bossOnly)
	}

	/** Whether the crafter's own skill can craft [code] at all (a recipe exists and the level is met). */
	private suspend fun Character.canCraft(code: String): Boolean {
		val recipe = runCatching { craft.recipe(code) }.getOrNull() ?: return false
		val skill = recipe.skill ?: return false
		val level = recipe.level ?: return false
		return craftLevelOf(skill) >= level
	}

	private fun Character.craftLevelOf(skill: CraftSkill): Int = when (skill) {
		CraftSkill.WEAPONCRAFTING -> weaponcraftingLevel
		CraftSkill.GEARCRAFTING -> gearcraftingLevel
		CraftSkill.JEWELRYCRAFTING -> jewelrycraftingLevel
		CraftSkill.COOKING -> cookingLevel
		CraftSkill.WOODCUTTING -> woodcuttingLevel
		CraftSkill.MINING -> miningLevel
		CraftSkill.ALCHEMY -> alchemyLevel
	}

	/**
	 * Part 2: grind the cheapest-in-time recipe. Leveling crafts are recycled
	 * straight away (roadmap #16): the reclaimed materials go back to the
	 * bank and pay for the next craft, so a pass runs [GRIND_CYCLES] crafts
	 * (the recycle can keep a recipe fed forever) before ending; the next
	 * pass re-plans and continues. When the bank cannot pay, one self-gathered
	 * top-up ends the grind for this pass. Falls back to the next-cheapest
	 * recipe when even gathering cannot supply one.
	 */
	private suspend fun grind(crafter: Character): Step {
		var current = crafter
		var worked = false
		val choices = planner.grindChoices(current)
		if (choices.isEmpty()) {
			log.warn("{}: nothing craftable to grind — no recipe at his skill levels.", current.name)
			return Step(current, false)
		}
		for (choice in choices.take(GRIND_ATTEMPTS)) {
			var cycles = 0
			while (cycles < GRIND_CYCLES) {
				val crafted = craftWithMaterials(current, choice.code, 1, allowGather = false, recycle = true) ?: break
				current = crafted
				worked = true
				cycles++
			}
			if (cycles == GRIND_CYCLES) {
				log.info(
					"{} ground {} ×{} (craft-and-recycle) this pass — {} XP/s; the next pass continues.",
					current.name, choice.code, cycles, "%.2f".format(choice.xpPerSecond),
				)
				return Step(current, true)
			}
			val toppedUp = craftWithMaterials(current, choice.code, 1, allowGather = true, recycle = true)
			if (toppedUp != null) {
				log.info(
					"{} ground {} — {} XP per ~{}s craft ({} XP/s) this pass.",
					current.name, choice.code, choice.xpPerCraft, choice.secondsPerCraft,
					"%.2f".format(choice.xpPerSecond),
				)
				return Step(toppedUp, true)
			}
			log.info("{}: cannot acquire the materials for \"{}\" — trying the next cheapest.", current.name, choice.code)
		}
		return Step(current, worked)
	}

	/**
	 * Craft [quantity] of [itemCode]: withdraw the recipe's materials from
	 * the bank, craft at the workshop, bank the products. With [recycle] the
	 * products are recycled at the workshop first (leveling crafts, #16).
	 *
	 * When the bank is short and [allowGather], the shortfall is resolved
	 * cheapest-first:
	 *  1. **refine from the bank** ([refineMissing]) — a missing intermediate
	 *     (a copper bar, a plank) is crafted from banked raw materials before
	 *     anyone is asked to gather more;
	 *  2. **delegate** what the crew produces, in chunks;
	 *  3. **gather or merchant-buy** the rest ([acquireOwn]).
	 *
	 * **Cooking only consumes the bank**: a cooking recipe (and the whole
	 * chain that serves it) never delegates to the crew, gathers or buys from
	 * a merchant — it cooks only from ingredients already banked (eggs, meat,
	 * fish). A shortfall gives up (null) and the next pass retries once stock
	 * is there. Alchemy and the other skills acquire as usual. [bankOnly]
	 * carries that decision down the refinement chain.
	 *
	 * Otherwise it gives up (null). [resolving] is the recipe chain in
	 * progress, so a cyclic recipe never recurses forever. The material check
	 * is local, so the bank withdraw cannot fail as a game error.
	 */
	private suspend fun craftWithMaterials(
		character: Character,
		itemCode: String,
		quantity: Int,
		allowGather: Boolean,
		recycle: Boolean = false,
		resolving: MutableSet<String> = mutableSetOf(),
		goal: String = itemCode,
		bankOnly: Boolean = false,
	): Character? {
		val recipe = craft.recipe(itemCode)
		// Cooking leaves the ingredients another trade also crafts with, so a
		// shared material is never consumed by food.
		if (recipe.skill == CraftSkill.COOKING &&
			recipe.items.any { planner.usedOutside(it.code, CraftSkill.COOKING) }
		) {
			log.info(
				"{}: \"{}\" needs an ingredient another trade uses too — cooking skips it.",
				character.name, itemCode,
			)
			return null
		}
		val bankOnlyChain = bankOnly || recipe.skill == CraftSkill.COOKING
		val needed = craft.materials(recipe, quantity)
		var current = character
		var missing = shortfalls(needed)
		if (missing.any { it.first in abandonedMaterials }) return null

		if (missing.isNotEmpty() && allowGather) {
			refineMissing(current, missing, resolving, goal, bankOnlyChain)?.let {
				current = it
				missing = shortfalls(needed)
			}
			if (missing.any { it.first in abandonedMaterials }) return null
		}
		if (missing.isNotEmpty()) {
			if (!allowGather) return null
			// Cooking never leaves the bank: no delegation, no gathering and no
			// merchant buy for its ingredients.
			if (bankOnlyChain) return null
			val (mine, theirs) = missing.partition { producerOf(it.first) == null }

			// The crew covers the delegatable shortfall in chunks — we do NOT
			// also gather it ourselves: over-gathering stops here. The craft
			// waits for the chunks to bank.
			theirs.forEach { (code, quantity) ->
				bus.queueWork(
					requester = current.name,
					itemCode = code,
					quantity = quantity,
					wake = producerOf(code),
					goal = goal,
				)
			}
			if (theirs.isNotEmpty()) {
				log.info(
					"{}: {} of \"{}\" delegated to the crew in chunks — waiting for the bank.",
					current.name, missing.sumOf { it.second }, missing.map { it.first }.distinct(),
				)
				return null
			}

			current = acquireOwn(current, mine, goal) ?: return null
		}
		return production.craftFromBank(current, itemCode, quantity, recycle = recycle)
	}

	/** What [needed] still lacks against the bank, as code → shortfall. */
	private suspend fun shortfalls(needed: List<SimpleItem>): List<Pair<String, Int>> {
		val stock = bank.contents()
		return needed.mapNotNull { want ->
			val shortfall = want.quantity - (stock[want.code] ?: 0)
			if (shortfall > 0) want.code to shortfall else null
		}
	}

	/**
	 * Refine the [missing] materials the bank can already pay for: every
	 * shortfall that is itself craftable at the crafter's skill level is
	 * crafted through the same ladder (its own inputs may refine, delegate or
	 * be gathered in turn). [resolving] breaks recipe cycles.
	 *
	 * Returns the post-bank character when at least one intermediate was
	 * crafted, null when none was (nothing refinable, or all of it is waiting
	 * on the crew): the outer craft then falls through to its usual
	 * delegation/gathering. [bankOnly] carries the outer craft's sourcing
	 * decision into the intermediates, so a cooking chain stays bank-only too.
	 */
	private suspend fun refineMissing(
		character: Character,
		missing: List<Pair<String, Int>>,
		resolving: MutableSet<String>,
		goal: String,
		bankOnly: Boolean,
	): Character? {
		var current = character
		var refined = false
		for ((code, shortfall) in missing) {
			if (code in resolving || !current.canCraft(code)) continue
			resolving += code
			val crafted = try {
				craftWithMaterials(
					current, code, shortfall,
					allowGather = true, resolving = resolving, goal = goal, bankOnly = bankOnly,
				)
			} finally {
				resolving -= code
			}
			if (crafted != null) {
				current = crafted
				refined = true
			}
		}
		return if (refined) current else null
	}

	/**
	 * Acquire the [missing] materials nobody in the crew produces: gather
	 * what the crafter can gather himself, buy the rest from an NPC merchant
	 * (grinding the merchant's currency first when that is a gatherable
	 * item). Null when one material can be neither gathered nor bought.
	 */
	private suspend fun acquireOwn(character: Character, missing: List<Pair<String, Int>>, goal: String): Character? {
		var current = character
		val toGather = mutableListOf<Pair<String, Int>>()
		for ((code, quantity) in missing) {
			val resource = gameApi.docs.resources.getAll(drop = code, page = 1, size = 1).data.firstOrNull()
			if (resource != null && current.gatheringLevel(resource.skill) >= resource.level) {
				toGather += code to quantity
				continue
			}
			current = buyFromMerchant(current, code, quantity, goal) ?: return null
		}
		if (toGather.isEmpty()) return current
		return gatherMaterials(current, toGather)
	}

	/**
	 * Buy [quantity] of [code] from a merchant (#11). When the currency is
	 * short: a currency item is ground like any material (delegated when a
	 * crew member produces it, gathered by the crafter otherwise) and the
	 * purchase retried; a gold shortfall cannot be ground yet, so the pass
	 * gives up on it.
	 */
	private suspend fun buyFromMerchant(character: Character, code: String, quantity: Int, goal: String): Character? {
		val offer = merchant.offerFor(character, code, quantity) ?: return null
		var current = character
		val shortfall = merchant.currencyShortfall(current, offer, quantity)
		if (shortfall != null) {
			val (currency, amount) = shortfall
			if (currency == MerchantService.GOLD) {
				abandonedMaterials += code
				log.info(
					"{}: \"{}\" is sold for {} gold but the bank is short {} — abandoning the crafts that need it until restart.",
					current.name, code, offer.total(quantity), amount,
				)
				return null
			}
			val producer = producerOf(currency)
			if (producer != null) {
				bus.queueWork(
					requester = current.name,
					itemCode = currency,
					quantity = amount,
					wake = producer,
					goal = goal,
				)
				log.info(
					"{}: the merchant's currency \"{}\" is delegated to the crew ({} ×) before buying \"{}\".",
					current.name, currency, amount, code,
				)
				return null
			}
			val resource = gameApi.docs.resources.getAll(drop = currency, page = 1, size = 1).data.firstOrNull()
			if (resource == null || current.gatheringLevel(resource.skill) < resource.level) return null
			current = gatherMaterials(current, listOf(currency to amount)) ?: return null
		}
		return merchant.buy(current, offer, quantity)
	}

	/**
	 * The roster member best placed to produce a material: the gatherer of
	 * its resource, the fighter when only monsters drop it
	 * ([RoamingCombatService] grinds it), null when nobody does (fishing
	 * today): those stay the crafter's own to gather.
	 *
	 * It is only the **wake hint** of queued work now: the chunk itself is a
	 * free pool entry that any character able to serve it may claim.
	 */
	private suspend fun producerOf(code: String): String? {
		val skill = costs.resourceDropping(code)?.skill
		if (skill == null) {
			val droppedByMonster = gameApi.docs.monsters.getAll(drop = code, page = 1, size = 1).data.isNotEmpty()
			return if (droppedByMonster) CharacterRoster.byRole(CharacterRole.FIGHTER)?.name else null
		}
		val role = when (skill) {
			GatheringSkill.MINING -> CharacterRole.MINER
			GatheringSkill.WOODCUTTING -> CharacterRole.WOODWORKER
			GatheringSkill.ALCHEMY -> CharacterRole.ALCHEMIST_COOK
			GatheringSkill.FISHING -> return null
		}
		return CharacterRoster.byRole(role)?.name
	}
	/**
	 * Gather the [missing] materials (code to shortfall) ourselves at the
	 * nearest resource tiles, when the crafter's gathering skill suffices —
	 * monster drops and over-leveled resources return null (not
	 * self-gatherable).
	 *
	 * The bag is banked whenever it nears full (the shared unload threshold,
	 * [InventoryFill]) and the tile is walked back to: the byproducts that
	 * fill the bag while chasing a rare drop no longer strand the demand, and
	 * a bag already full on entry is emptied before gathering. A full bag that
	 * yielded none of [code] since the last bank means the tile does not drop
	 * it: give up instead of banking junk forever. The gathered units end up
	 * in the bank, so the following bank-first craft finds them.
	 */
	private suspend fun gatherMaterials(character: Character, missing: List<Pair<String, Int>>): Character? {
		var current = character
		for ((code, quantity) in missing) {
			val resource = gameApi.docs.resources.getAll(drop = code, page = 1, size = 1).data.firstOrNull()
				?: return null
			val level = current.gatheringLevel(resource.skill)
			if (level < resource.level) return null

			val tile = movement.nearestTile(current, contentCode = resource.code)
			var stashed = 0
			var carried = current.unitsOf(code)
			var lastBanked = -1
			while (stashed + carried < quantity) {
				if (InventoryFill.isNearFull(current)) {
					if (lastBanked >= 0 && stashed + carried == lastBanked) {
						log.warn(
							"{}: the bag filled before gathering {} ×\"{}\" — giving up on this demand.",
							current.name, quantity, code,
						)
						return null
					}
					stashed += carried
					current = movement.moveToNearestAvailableBank(current)
					current = bank.depositAll(current)
					carried = current.unitsOf(code)
					lastBanked = stashed
					current = movement.moveTo(current, tile)
					continue
				}
				current = movement.moveTo(current, tile)
				current = gathering.gather(current)
				carried = current.unitsOf(code)
			}
		}
		current = movement.moveToNearest(current, MapContentType.BANK)
		return bank.depositAll(current)
	}

	private fun Character.unitsOf(code: String): Int =
		inventory.filter { it.code == code }.sumOf { it.quantity }

	companion object {
		/** Free bank slots below which the next bank expansion is bought (when the bank can pay). */
		private const val BANK_FREE_SLOTS = 10

		/** How many grind recipes (best-first) are attempted when materials run out entirely. */
		private const val GRIND_ATTEMPTS = 3

		/**
		 * Craft-and-recycle cycles per grind pass: recycling returns materials,
		 * so a recipe can feed itself forever (a one-material recipe exactly
		 * does) — the pass is bounded here and the next pass continues.
		 */
		private const val GRIND_CYCLES = 10

		/**
		 * Levels below the craft level past which a banked piece is obsolete:
		 * the craft XP formula already zeroes past ten levels above a recipe
		 * ([CraftXp]), so such gear teaches nothing and serves nothing.
		 */
		private const val OBSOLETE_GAP = 10

		/** Obsolete gear units recycled per pass: a cleanup at the loop start, not a job. */
		private const val MAX_GEAR_RECYCLES = 10

		/** The wearable gear types the cleanup considers (the slots the crew dresses). */
		private val GEAR_TYPES = setOf(
			"weapon", "shield", "helmet", "body_armor", "leg_armor", "boots", "ring", "amulet",
		)

		/** The three crafting skills whose workshops host the crafter's recycling. */
		private val CRAFTER_SKILLS = setOf(
			CraftSkill.WEAPONCRAFTING, CraftSkill.GEARCRAFTING, CraftSkill.JEWELRYCRAFTING,
		)

		/** Gear pieces crafted per pass: the stock builds up over passes, not in one. */
		private const val MAX_GEAR_CRAFTS = 5

		/** Task-material gear is scarce: at most one such piece per pass. */
		private const val MAX_RARE_CRAFTS = 1

		/** Gear crafts attempted per pass, so a pass cannot probe the whole stock when materials are short. */
		private const val MAX_GEAR_ATTEMPTS = 6
	}
}
