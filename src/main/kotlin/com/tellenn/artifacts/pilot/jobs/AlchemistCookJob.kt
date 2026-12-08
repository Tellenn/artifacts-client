package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.pilot.CharacterRole
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.ALCHEMIST_COOK] (Aerith, skin `sorcerer`).
 *
 * Starter: work the nearest sunflower field — fill the bag with sunflowers,
 * bank them. No product yet: sunflowers are a raw alchemy material; potions
 * and cooked food come when the crafting side of the role is detailed.
 */
@Service
class AlchemistCookJob(
	private val work: ResourceProduction,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.ALCHEMIST_COOK

	override suspend fun pass(name: String) = work.pass(name, SPEC)

	companion object {
		/** Sunflower fields, gathered and banked as-is. */
		val SPEC = ResourceProduction.Spec(
			resource = "sunflower_field",
			skill = GatheringSkill.ALCHEMY,
			product = null,
		)
	}
}
