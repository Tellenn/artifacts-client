package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.item.Item
import org.springframework.stereotype.Service

/**
 * A teleport consumable from the item catalog: its [item] entry and the map
 * its `teleport` effect lands on.
 */
data class TeleportPotion(val item: Item, val destinationMapId: Int)

/** A food consumable from the item catalog: its [item] entry and the HP its `heal` effect restores. */
data class Food(val item: Item, val heal: Int)

/**
 * How a potion is stocked (roadmap #21). A potion with several effects takes
 * the first matching kind: healing (the highest target) wins over teleport.
 */
enum class PotionKind {
	/** Restores HP (`restore` / `splash_restore`) — the crew's survival stock. */
	HEALING,

	/** A `teleport` potion — travel stock. */
	TELEPORT,

	/** Every other potion: damage/resistance boosts, antidotes, … */
	OTHER,
}

/** A potion of the item catalog: its [item] entry and how it is stocked ([kind]). */
data class Potion(val item: Item, val kind: PotionKind)

/**
 * Supplies the consumables the item catalog knows, by code.
 *
 * Nothing here is required for the crew to work ([Empty] answers nothing):
 * movement walks without teleport stock, a fighter fights without food, and
 * the alchemist brews nothing without potions. The catalog-backed
 * [GameConsumableCatalog] is the production implementation.
 */
interface ConsumableCatalog {

	/** Teleport consumables (code → potion); the item's `teleport` effect is its destination. */
	suspend fun teleportPotions(): Map<String, TeleportPotion>

	/** Food consumables (code → food); the item's `heal` effect is its HP restore. */
	suspend fun food(): Map<String, Food>

	/** Every potion (code → potion), across the catalog's item types. Inert by default. */
	suspend fun potions(): Map<String, Potion> = emptyMap()

	/** Nothing known: no teleport potions, no food, no potions. */
	object Empty : ConsumableCatalog {
		override suspend fun teleportPotions(): Map<String, TeleportPotion> = emptyMap()
		override suspend fun food(): Map<String, Food> = emptyMap()
		override suspend fun potions(): Map<String, Potion> = emptyMap()
	}
}

/**
 * The consumables of the live item catalog, fetched once and cached: every
 * `consumable` and `utility` item, split into teleport potions (`teleport`
 * effect), food (`heal` effect) and potions (`potion` subtype). Teleport
 * potions are `consumable` items and combat potions `utility` ones in the live
 * catalog; the scan reads both types so a potion is never missed by its type.
 */
@Service
class GameConsumableCatalog(private val gameApi: GameApi) : ConsumableCatalog {

	private data class Scan(
		val teleportPotions: Map<String, TeleportPotion>,
		val food: Map<String, Food>,
		val potions: Map<String, Potion>,
	)

	@Volatile
	private var cache: Scan? = null

	override suspend fun teleportPotions(): Map<String, TeleportPotion> = scan().teleportPotions

	override suspend fun food(): Map<String, Food> = scan().food

	override suspend fun potions(): Map<String, Potion> = scan().potions

	private suspend fun scan(): Scan = cache ?: fetch().also { cache = it }

	private suspend fun fetch(): Scan {
		val consumables = allOfType(CONSUMABLE_TYPE)
		val utilities = allOfType(UTILITY_TYPE)
		val all = consumables + utilities
		val teleportPotions = all.mapNotNull { item ->
			val destination = item.effects.firstOrNull { it.code == TELEPORT_EFFECT }?.value ?: return@mapNotNull null
			item.code to TeleportPotion(item, destination)
		}.toMap()
		val food = consumables.mapNotNull { item ->
			val heal = item.effects.firstOrNull { it.code == HEAL_EFFECT }?.value ?: return@mapNotNull null
			item.code to Food(item, heal)
		}.toMap()
		val potions = all.filter { it.subtype == POTION_SUBTYPE }
			.associate { it.code to Potion(it, kindOf(it)) }
		return Scan(teleportPotions, food, potions)
	}

	/** Every catalog item of [type], following pagination. */
	private suspend fun allOfType(type: String): List<Item> {
		val size = 100
		val first = gameApi.docs.items.getAll(type = type, page = 1, size = size)
		return first.data + (2..first.pages).flatMap { page ->
			gameApi.docs.items.getAll(type = type, page = page, size = size).data
		}
	}

	private fun kindOf(item: Item): PotionKind = when {
		item.effects.any { it.code in HEALING_EFFECTS } -> PotionKind.HEALING
		item.effects.any { it.code == TELEPORT_EFFECT } -> PotionKind.TELEPORT
		else -> PotionKind.OTHER
	}

	private companion object {
		/** Item type of the food and teleport catalog entries. */
		const val CONSUMABLE_TYPE = "consumable"

		/** Item type of the combat potions (utility slots). */
		const val UTILITY_TYPE = "utility"

		/** Subtype every potion carries, whatever its item type. */
		const val POTION_SUBTYPE = "potion"

		/** Effect code of a teleport consumable; its value is the destination map id. */
		const val TELEPORT_EFFECT = "teleport"

		/** Effect code of a food consumable; its value is the HP restored. */
		const val HEAL_EFFECT = "heal"

		/** Effect codes of healing potions: single-target and ally splash restore. */
		val HEALING_EFFECTS = setOf("restore", "splash_restore")
	}
}
