package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Recycling knowledge and execution (roadmap #16): what a recycle returns,
 * what the enhanced mode costs, and the recycle action itself.
 *
 * A recycle breaks a crafted item back into a random part of its recipe's
 * materials: `floor((recipe units − 1) / 5) + 1` units, minimum 1. Enhanced
 * recycling recovers 30% more (rounded, capped at the recipe's units) for
 * `recipe units × quantity × gold per ingredient`, the price per ingredient
 * growing with the item's level (official recycling concept page).
 *
 * Low-level: it reads the item catalog and calls the recycling action API
 * directly. Moving to a workshop and carrying the item (and enhanced gold) is
 * the caller's business.
 */
@Service
class RecyclingService(
	private val gameApi: GameApi,
) {

	/**
	 * Whether to recycle [itemCode] right now and how: null keeps the item
	 * (the catalog says it is not recyclable), otherwise the gold to carry
	 * when enhanced recycling is worth paying for (null = recycle plain).
	 *
	 * Paying is worth it only when it **buys** materials: the 30% bonus
	 * rounds away for small recipes, so an enhanced recycle that returns the
	 * same count as the free one is never paid for. Otherwise enhanced wins
	 * whenever the bank (plus carried gold) can afford it.
	 *
	 * [bankGold] is the caller's local bank state, not a live read: planning ran
	 * on every recyclable candidate of every pass, and one `GET my/bank` per
	 * plan drained the hourly quota (docs/bugs.md).
	 */
	suspend fun plan(character: Character, itemCode: String, quantity: Int, bankGold: Int): RecyclePlan? {
		val item = gameApi.docs.items.get(itemCode)
		if (!item.recyclable) return null
		val units = item.craft?.items?.sumOf { it.quantity } ?: 0
		val cost = units * quantity * goldPerIngredient(item.level)
		val worthIt = cost > 0 && enhancedRecovery(units) > normalRecovery(units) &&
			bankGold + character.gold >= cost
		return RecyclePlan(goldForEnhanced = cost.takeIf { worthIt })
	}

	/**
	 * Recycle [quantity] of [itemCode] where the character stands (a workshop
	 * of the item's skill, with the item and any enhanced gold in hand) and
	 * return the post-action character.
	 */
	suspend fun recycle(character: Character, itemCode: String, quantity: Int, enhanced: Boolean): Character {
		val result = gameApi.actions.characters.recycling(character.name, itemCode, quantity, enhanced)
		val drops = result.details.items.joinToString(", ") { "${it.code} ×${it.quantity}" }
		log.info(
			"{} recycled {} ×\"{}\" ({}) → {}.",
			character.name, quantity, itemCode,
			if (enhanced) "enhanced, ${result.details.gold} gold" else "plain",
			drops.ifEmpty { "no materials" },
		)
		return result.character
	}

	/**
	 * What recycling [itemCode] would decide: [goldForEnhanced] is the gold to
	 * carry for enhanced recycling (non-null only when it recovers more than
	 * the free mode and the bank can pay it).
	 */
	data class RecyclePlan(
		val goldForEnhanced: Int?,
	) {
		val enhanced: Boolean get() = goldForEnhanced != null
	}

	companion object {
		/** Materials a plain recycle of a [units]-unit recipe returns (official formula, minimum 1). */
		fun normalRecovery(units: Int): Int = floor((units - 1) / 5.0).toInt() + 1

		/** Materials enhanced recycling returns: 30% more, rounded, capped at the recipe's units. */
		fun enhancedRecovery(units: Int): Int = min(units, (normalRecovery(units) * 1.3).roundToInt())

		/** Gold per recipe ingredient for enhanced recycling, by the item's level (official table). */
		fun goldPerIngredient(level: Int): Int = when {
			level <= 20 -> 5
			level <= 30 -> 10
			level <= 40 -> 15
			level <= 45 -> 20
			else -> 25
		}

		private val log = LoggerFactory.getLogger(RecyclingService::class.java)
	}
}
