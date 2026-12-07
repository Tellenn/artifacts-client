package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import org.springframework.stereotype.Service

/**
 * Crafting knowledge and execution: what an item needs (its recipe, from the
 * item catalog), where it is crafted (which workshop), and the craft action
 * itself. Getting the materials — gathering, bank withdrawal — is NOT this
 * service's business; it only knows how to turn present materials into items.
 *
 * Low-level: it calls the item catalog and the crafting action API directly.
 */
@Service
class CraftService(
	private val gameApi: GameApi,
) {

	/**
	 * The recipe of [itemCode] — fails loudly when the item is not craftable
	 * (no recipe in the catalog).
	 */
	suspend fun recipe(itemCode: String): Craft {
		val craft = gameApi.docs.items.get(itemCode).craft
		return checkNotNull(craft) { "Item \"$itemCode\" is not craftable — the catalog lists no recipe." }
	}

	/** The materials needed to craft [quantity] of the item this [recipe] makes (per-craft cost × quantity). */
	fun materials(recipe: Craft, quantity: Int): List<SimpleItem> =
		recipe.items.map { it.copy(quantity = it.quantity * quantity) }

	/**
	 * The content code of the workshop tiles hosting [recipe]'s craft skill,
	 * e.g. "weaponcrafting" — fails loudly for a recipe without a skill.
	 */
	fun workshopCode(recipe: Craft): String {
		val skill = checkNotNull(recipe.skill) { "The recipe lists no craft skill — no workshop hosts it." }
		return skill.wireName
	}

	/** Craft [quantity] of [itemCode] where the character stands; the game enforces the materials and level. */
	suspend fun craft(character: Character, itemCode: String, quantity: Int): Character =
		gameApi.actions.characters.crafting(character.name, itemCode, quantity).character
}

/** The wire name of a craft skill — also the content code of its workshop tiles. */
val CraftSkill.wireName: String
	get() = when (this) {
		CraftSkill.WEAPONCRAFTING -> "weaponcrafting"
		CraftSkill.GEARCRAFTING -> "gearcrafting"
		CraftSkill.JEWELRYCRAFTING -> "jewelrycrafting"
		CraftSkill.COOKING -> "cooking"
		CraftSkill.WOODCUTTING -> "woodcutting"
		CraftSkill.MINING -> "mining"
		CraftSkill.ALCHEMY -> "alchemy"
	}
