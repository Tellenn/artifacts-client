package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.engine.WorkPool
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The material ladder as a narrow seam: craft [quantity] of [itemCode] for
 * [character], or null when the materials cannot be acquired this pass.
 * [CraftSourcing] is the production implementation; the potion stock
 * (roadmap #21) reuses it so brewing never re-implements acquisition.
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
 * Every craft runs through the one acquisition ladder ([CraftSourcing],
 * audit Phase 2b): bank first, refine, delegate to the crew in chunks,
 * gather or merchant-buy the rest — this pass only decides *what* to make
 * (the gear demands, the grind recipe, the recycle candidates) and runs
 * the trips.
 */
@Service
class CraftProgressionService(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val craft: CraftService,
	private val recycling: RecyclingService,
	private val planner: CraftPlanner,
	private val pool: WorkPool,
	private val sourcing: CraftSourcing,
) {

	private val log = LoggerFactory.getLogger(CraftProgressionService::class.java)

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
		pool.queue().filter { it.requester == requester }.map { it.itemCode }.toSet()

	/** A pass step's result: the character, whether that step did any work, and uncraftable needs. */
	private data class Step(
		val character: Character,
		val worked: Boolean,
		val bossOnlyNeeds: List<String> = emptyList(),
	)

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
			val crafted = sourcing.craftWithMaterials(current, demand.code, demand.quantity, allowGather = true)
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
				if (!sourcing.canCraft(current, demand.code)) bossOnly += demand.code
			}
		}
		return Step(current, worked, bossOnly)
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
				val crafted = sourcing.craftWithMaterials(current, choice.code, 1, allowGather = false, recycle = true) ?: break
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
			val toppedUp = sourcing.craftWithMaterials(current, choice.code, 1, allowGather = true, recycle = true)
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
