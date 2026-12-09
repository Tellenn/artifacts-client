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
 * Supplies the consumables the item catalog knows, by code.
 *
 * Nothing here is required for the crew to work ([Empty] answers nothing):
 * movement walks without teleport stock, and a fighter fights without food.
 * The catalog-backed [GameConsumableCatalog] is the production implementation.
 */
interface ConsumableCatalog {

	/** Teleport consumables (code → potion); the item's `teleport` effect is its destination. */
	suspend fun teleportPotions(): Map<String, TeleportPotion>

	/** Food consumables (code → food); the item's `heal` effect is its HP restore. */
	suspend fun food(): Map<String, Food>

	/** Nothing known: no teleport potions, no food. */
	object Empty : ConsumableCatalog {
		override suspend fun teleportPotions(): Map<String, TeleportPotion> = emptyMap()
		override suspend fun food(): Map<String, Food> = emptyMap()
	}
}

/**
 * The consumables of the live item catalog, fetched once and cached: every
 * `consumable` item, split into teleport potions (`teleport` effect) and food
 * (`heal` effect). All teleport potions in the live catalog are `consumable`
 * potions; a teleport item of another type would need this scan widened.
 */
@Service
class GameConsumableCatalog(private val gameApi: GameApi) : ConsumableCatalog {

	private data class Scan(
		val teleportPotions: Map<String, TeleportPotion>,
		val food: Map<String, Food>,
	)

	@Volatile
	private var cache: Scan? = null

	override suspend fun teleportPotions(): Map<String, TeleportPotion> = scan().teleportPotions

	override suspend fun food(): Map<String, Food> = scan().food

	private suspend fun scan(): Scan = cache ?: fetch().also { cache = it }

	private suspend fun fetch(): Scan {
		val size = 100
		val first = gameApi.docs.items.getAll(type = "consumable", page = 1, size = size)
		val all = first.data + (2..first.pages).flatMap { page ->
			gameApi.docs.items.getAll(type = "consumable", page = page, size = size).data
		}
		val teleportPotions = all.mapNotNull { item ->
			val destination = item.effects.firstOrNull { it.code == TELEPORT_EFFECT }?.value ?: return@mapNotNull null
			item.code to TeleportPotion(item, destination)
		}.toMap()
		val food = all.mapNotNull { item ->
			val heal = item.effects.firstOrNull { it.code == HEAL_EFFECT }?.value ?: return@mapNotNull null
			item.code to Food(item, heal)
		}.toMap()
		return Scan(teleportPotions, food)
	}

	private companion object {
		/** Effect code of a teleport consumable; its value is the destination map id. */
		const val TELEPORT_EFFECT = "teleport"

		/** Effect code of a food consumable; its value is the HP restored. */
		const val HEAL_EFFECT = "heal"
	}
}
