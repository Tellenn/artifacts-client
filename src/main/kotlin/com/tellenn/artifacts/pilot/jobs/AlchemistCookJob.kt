package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.services.AlchemistLevelPlanner
import com.tellenn.artifacts.services.AlchemistLevelPlanner.Activity
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.ConsumableStockService
import com.tellenn.artifacts.services.CookRotation
import com.tellenn.artifacts.services.HuntFallback
import com.tellenn.artifacts.services.MaterialCrafter
import com.tellenn.artifacts.services.TaskGearService
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.ALCHEMIST_COOK] (Aerith, skin `sorcerer`).
 *
 * Every pass, in order:
 *  0. **cook what the bank offers** ([AlchemistLevelPlanner.cookChoices]): a
 *     cooking recipe the bank can fully pay for, with no ingredient another
 *     trade uses, is cooked right away - there is no food reserve target, and
 *     a rotation works every payable recipe so no pile starves;
 *  1. **keep the crew's potion reserve stocked** (#21,
 *     [ConsumableStockService.restockPotions]): a potion under half its target
 *     is brewed back up through the shared material ladder;
 *  2. **level** ([AlchemistLevelPlanner]) when no stock needs her: her
 *     lowest of fishing, cooking and alchemy is trained next, ranked with the
 *     bank taken into account (a banked material is cheaper than one to
 *     acquire). Fishing works a spot, cooking/alchemy craft a recipe of that
 *     skill;
 *  3. otherwise the starter pass serves queued material chunks. It only
 *     harvests the sunflower field when the bank cannot cover what her
 *     craftable recipes consume; a pass with nothing else to do runs one task
 *     instead of harvesting.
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
		if (cook != null && levelCraft(character, cook.code)) {
			rotation.record(cook.code)
			objective.say("Je cuisine ${cook.code}")
			return
		}
		val potions = stock.restockPotions(character, brewer)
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
				if (!levelCraft(character, activity.code)) starterOrTask(name, character, bankStock, objective)
			}
			null -> starterOrTask(name, character, bankStock, objective)
		}
	}

	/**
	 * The last resort: the starter pass (chunks, hunt rule, bank refinement)
	 * with its raw harvest allowed only when the bank cannot cover what her
	 * craftable recipes consume. When that pass does nothing, one task pass
	 * runs instead of harvesting or idling.
	 */
	private suspend fun starterOrTask(
		name: String,
		character: Character,
		bankStock: Map<String, Int>,
		objective: PassObjective,
	) {
		val mayGather = levelPlanner.consumableUnits(character, STARTER_ITEM) > (bankStock[STARTER_ITEM] ?: 0)
		if (work.pass(name, SPEC, objective, gatherDefault = mayGather)) return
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
	 * XP (wisdom gear), up to [LEVEL_CYCLES] times or until materials run out
	 * (the next pass re-plans). Returns whether at least one craft landed.
	 */
	private suspend fun levelCraft(character: Character, code: String): Boolean {
		var current = taskGear.equipWisdomGear(character)
		var crafted = false
		repeat(LEVEL_CYCLES) {
			current = brewer.craft(current, code, 1) ?: return crafted
			crafted = true
		}
		return crafted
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

		/** Crafts per leveling pass: bounded, the next pass re-plans. */
		const val LEVEL_CYCLES = 5
	}
}
