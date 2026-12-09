package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.services.ConsumableStockService
import com.tellenn.artifacts.services.MaterialCrafter
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.ALCHEMIST_COOK] (Aerith, skin `sorcerer`).
 *
 * Every pass first keeps the crew's potion reserve stocked (#21,
 * [ConsumableStockService.restockPotions]): a potion under half its target is
 * brewed back up through the shared material ladder. When a brew landed the
 * pass ends; when materials are pending the pass falls through to the starter
 * gathering, which serves the queued material chunks first.
 *
 * Starter: work the nearest sunflower field — fill the bag with sunflowers,
 * bank them. Sunflowers are a raw alchemy material, so this is also the
 * alchemist's leveling activity while no potion needs her.
 */
@Service
class AlchemistCookJob(
	private val gameApi: GameApi,
	private val work: ResourceProduction,
	private val stock: ConsumableStockService,
	private val brewer: MaterialCrafter,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.ALCHEMIST_COOK

	override suspend fun pass(name: String) {
		val character = gameApi.docs.characters.get(name)
		val restock = stock.restockPotions(character, brewer)
		if (restock?.brewed == true) return
		work.pass(name, SPEC)
	}

	companion object {
		/** Sunflower fields, gathered and banked as-is. */
		val SPEC = ResourceProduction.Spec(
			resource = "sunflower_field",
			skill = GatheringSkill.ALCHEMY,
			product = null,
		)
	}
}
