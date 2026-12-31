package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.engine.CharacterJob
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.services.AlchemistLevelPlanner
import com.tellenn.artifacts.services.AlchemistLevelPlanner.Activity
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.ConsumableStockService
import com.tellenn.artifacts.services.CookRotation
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.HuntFallback
import com.tellenn.artifacts.services.InventoryFill
import com.tellenn.artifacts.services.MaterialCrafter
import com.tellenn.artifacts.services.TaskGearService
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.ALCHEMIST_COOK] (Aerith, skin `sorcerer`).
 *
 * Every pass, in order:
 *  0. **cook what the bank offers** ([AlchemistLevelPlanner.cookChoices]): a
 *     cooking recipe the bank can fully pay for, with no ingredient another
 *     trade uses, is cooked right away in one batch sized by the bank stock
 *     and the bag ([levelCraft]) - there is no food reserve target, and a
 *     rotation works every payable recipe so no pile starves;
 *  1. **keep the crew's potion reserve stocked** (#21,
 *     [ConsumableStockService.restockPotions]): a potion under half its
 *     target whose materials the crew can supply is brewed back up through
 *     the shared material ladder; a kind nobody can serve is skipped, and
 *     with nothing servable she falls through to her leveling flow;
 *  2. **level** ([AlchemistLevelPlanner]) when no stock needs her: her
 *     lowest of fishing, cooking and alchemy is trained next, ranked with the
 *     bank taken into account (a banked material is cheaper than one to
 *     acquire). Fishing works a spot, cooking/alchemy craft a recipe of that
 *     skill;
 *  3. otherwise the starter pass serves queued material chunks. It only
 *     harvests the sunflower field when the bank cannot cover what her
 *     craftable recipes consume; a pass with nothing else to do runs a
 *     fishing pass at the best spot she unlocks, and only does one task when
 *     she cannot fish yet.
 *
 * A landed brew or cook ends the pass; a pending material shortfall falls
 * through to the starter pass, which serves the queued chunks first.
 */
@Service
class AlchemistCookJob(
	private val gameApi: GameApi,
	private val work: ResourceProduction,
	private val stock: ConsumableStockService,
	private val brewer: MaterialCrafter,
	private val craft: CraftService,
	private val levelPlanner: AlchemistLevelPlanner,
	private val taskGear: TaskGearService,
	private val bank: BankService,
	private val hunt: HuntFallback,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.ALCHEMIST_COOK

	override val passLabel: String = "Je prépare"

	/** Which of the bank's simple cooking recipes to cook next: none starves. */
	private val rotation = CookRotation()

	override suspend fun pass(name: String, objective: PassObjective) {
		val character = gameApi.docs.characters.get(name)
		val bankStock = bank.contents()
		objective.say("Je ravitaille l'équipe")
		val cook = rotation.next(levelPlanner.cookChoices(character, bankStock).orEmpty())
		if (cook != null && levelCraft(character, cook.code, bankStock)) {
			rotation.record(cook.code)
			objective.say("Je cuisine ${cook.code}")
			return
		}
		val crew = gameApi.docs.account.myCharacters()
		val potions = stock.restockPotions(character, crew, brewer)
		if (potions?.brewed == true) {
			objective.say("Je brasse des potions")
			return
		}
		if (potions != null) {
			// An attempt did acquisition work (or is waiting on materials):
			// let the starter pass serve the queued chunks.
			starterOrTask(name, character, bankStock, objective)
			return
		}
		when (val activity = levelPlanner.next(character, bankStock)) {
			is Activity.Fish -> {
				objective.say("Je pêche à ${activity.resource}")
				work.pass(name, fishingSpec(activity.resource), objective)
			}
			is Activity.Craft -> {
				objective.say("Je prépare ${activity.code}")
				// Cooking only consumes the bank: with no ingredients there is
				// nothing to craft, so the starter pass takes over.
				if (!levelCraft(character, activity.code, bankStock)) starterOrTask(name, character, bankStock, objective)
			}
			null -> starterOrTask(name, character, bankStock, objective)
		}
	}

	/**
	 * The last resort: the starter pass (chunks, hunt rule, bank refinement)
	 * with its raw harvest allowed only when the bank cannot cover what her
	 * craftable recipes consume. When that pass does nothing, a fishing pass
	 * at the best spot she unlocks runs instead of harvesting or idling -
	 * fishing is one of her trades and its catch feeds her recipes. A task
	 * runs only when she cannot fish yet.
	 */
	private suspend fun starterOrTask(
		name: String,
		character: Character,
		bankStock: Map<String, Int>,
		objective: PassObjective,
	) {
		val mayGather = levelPlanner.consumableUnits(character, STARTER_ITEM) > (bankStock[STARTER_ITEM] ?: 0)
		if (work.pass(name, SPEC, objective, gatherDefault = mayGather)) return
		val spot = levelPlanner.bestFishingSpot(character)
		if (spot != null) {
			objective.say("Stock de $STARTER_ITEM suffisant - je pêche à $spot")
			work.pass(name, fishingSpec(spot), objective)
			return
		}
		objective.say("Stock de $STARTER_ITEM suffisant - je fais une tâche")
		hunt.work(gameApi.docs.characters.get(name))
	}

	/** Gather at the chosen spot: the shared gatherer pass (gear, chunks, hunt rule, bank). */
	private fun fishingSpec(resource: String) = ResourceProduction.Spec(
		resource = resource,
		skill = GatheringSkill.FISHING,
	)

	/**
	 * Craft the leveling recipe through the material ladder, dressed for the
	 * XP (wisdom gear), in **one batch**: as many crafts as the bank can pay
	 * for right now and one bagful carries at the shared unload threshold
	 * ([bagBatches]). A banked pile drains in one craft action (one
	 * bank/workshop round trip) instead of one unit per trip. A recipe the
	 * bank cannot pay for at all is attempted once, so alchemy can still
	 * acquire its materials; a recipe the bag has no room for is **skipped**
	 * (strict zero — the pass falls through to its other work and the next
	 * pass crafts on a banked bag). Returns whether the craft landed.
	 */
	private suspend fun levelCraft(character: Character, code: String, stock: Map<String, Int>): Boolean {
		val recipe = craft.recipe(code)
		val payable = recipe.items.minOfOrNull { (stock[it.code] ?: 0) / it.quantity } ?: Int.MAX_VALUE
		// The bank-cannot-pay attempt is the ladder's acquisition trigger and
		// must survive the strict bag maths; a full bag is a plain skip.
		val batch = if (payable <= 0) 1 else minOf(payable, bagBatches(character, recipe))
		if (batch <= 0) return false
		return brewer.craft(taskGear.equipWisdomGear(character), code, batch) != null
	}

	/**
	 * How many crafts of [recipe] one bagful carries: the peak between the
	 * material units going in and the product units coming out, per craft,
	 * against the room left under [InventoryFill]'s 80% unload threshold —
	 * the shared batch maths ([InventoryFill.batchesFitting]). Zero when the
	 * bag has no room for a batch (the caller skips; only the bank-cannot-pay
	 * attempt may still fire, see [levelCraft]).
	 */
	private fun bagBatches(character: Character, recipe: Craft): Int {
		val perCraft = maxOf(
			recipe.items.sumOf { it.quantity },
			(recipe.quantity ?: 1).coerceAtLeast(1),
		)
		return InventoryFill.batchesFitting(InventoryFill.roomBeforeUnload(character), perCraft)
	}

	companion object {
		/** Sunflower fields, gathered and banked as-is. */
		val SPEC = ResourceProduction.Spec(
			resource = "sunflower_field",
			skill = GatheringSkill.ALCHEMY,
			product = null,
		)

		/** The starter resource's drop: what the gather guard measures against the bank. */
		const val STARTER_ITEM = "sunflower"
	}
}
