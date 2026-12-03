package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.services.CraftProgressionService
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.CRAFTER] (Renoir, skin `necromancer`).
 *
 * Progression crafter: level weapon/gear/jewelry crafting as fast as
 * possible — first the crew's current-tier gear, then the cheapest-in-time
 * grind recipe — all orchestrated in [CraftProgressionService]. Later: react
 * to material requests from the other loops (#4, the inter-character bus).
 */
@Service
class CrafterJob(
	private val gameApi: GameApi,
	private val progression: CraftProgressionService,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.CRAFTER

	override suspend fun pass(name: String) {
		val crafter = gameApi.docs.characters.get(name)
		val crew = CharacterRoster.all.map { gameApi.docs.characters.get(it.name) }
		progression.work(crafter, crew)
	}
}
