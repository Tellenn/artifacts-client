package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.services.AlchemistLevelPlanner
import com.tellenn.artifacts.services.AlchemistLevelPlanner.Activity
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.ConsumableStockService
import com.tellenn.artifacts.services.MaterialCrafter
import com.tellenn.artifacts.services.TaskGearService
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.ALCHEMIST_COOK] (Aerith, skin `sorcerer`).
 *
 * Every pass, in order:
 *  0. **cook what the bank offers** ([AlchemistLevelPlanner.quickCook]): a
 *     cooking recipe the bank can fully pay for, with no ingredient another
 *     trade uses, is cooked right away — even with the food stock at its
 *     target, it is quick XP and free food;
 *  1. **keep the crew's potion reserve stocked** (#21,
 *     [ConsumableStockService.restockPotions]): a potion under half its target
 *     is brewed back up through the shared material ladder;
 *  2. **keep the food reserve stocked** (#21/#22,
 *     [ConsumableStockService.restockFood]): the same policy for food, from
 *     banked ingredients (wolf meat) or freshly fished ones;
 *  3. **level** ([AlchemistLevelPlanner]) when no stock needs her: her
 *     lowest of fishing, cooking and alchemy is trained next, keeping the
 *     three trades roughly level. Fishing works a spot, cooking/alchemy
 *     craft the cheapest-in-time recipe of that skill;
 *  4. otherwise the starter gathering (sunflower field) serves queued
 *     material chunks and levels alchemy.
 *
 * A landed brew or cook ends the pass; a pending material shortfall falls
 * through to the starter gathering, which serves the queued chunks first.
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
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.ALCHEMIST_COOK

	override val passLabel: String = "Je prépare"

	override suspend fun pass(name: String, objective: PassObjective) {
		val character = gameApi.docs.characters.get(name)
		objective.say("Je ravitaille l'équipe")
		val quick = levelPlanner.quickCook(character, bank.contents())
		if (quick != null && levelCraft(character, quick)) {
			objective.say("Je cuisine ${quick.code}")
			return
		}
		val potions = stock.restockPotions(character, brewer)
		if (potions?.brewed == true) {
			objective.say("Je brasse des potions")
			return
		}
		val food = stock.restockFood(character, brewer)
		if (food?.cooked == true) {
			objective.say("Je cuisine")
			return
		}
		if (potions != null || food != null) {
			// An attempt did acquisition work (or is waiting on materials):
			// let the starter pass serve the queued chunks.
			work.pass(name, SPEC, objective)
			return
		}
		when (val activity = levelPlanner.next(character)) {
			is Activity.Fish -> {
				objective.say("Je pêche à ${activity.resource}")
				work.pass(name, fishingSpec(activity.resource), objective)
			}
			is Activity.Craft -> {
				objective.say("Je prépare ${activity.code}")
				// Cooking only consumes the bank: with no ingredients there is
				// nothing to craft, so the starter gathering takes the pass.
				if (!levelCraft(character, activity)) work.pass(name, SPEC, objective)
			}
			null -> work.pass(name, SPEC, objective)
		}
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
	private suspend fun levelCraft(character: Character, activity: Activity.Craft): Boolean {
		var current = taskGear.equipWisdomGear(character)
		var crafted = false
		repeat(LEVEL_CYCLES) {
			current = brewer.craft(current, activity.code, 1) ?: return crafted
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

		/** Crafts per leveling pass: bounded, the next pass re-plans. */
		const val LEVEL_CYCLES = 5
	}
}
