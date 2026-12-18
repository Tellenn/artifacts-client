package com.tellenn.artifacts.api.model.action

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CooledAction
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.shared.SkillDetails
import com.tellenn.artifacts.api.model.item.EquipmentItem
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapTransition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** CharacterTransitionDataSchema — result of moving through a map transition. */
@Serializable
data class TransitionActionData(
	/** "Cooldown details" */
	override val cooldown: Cooldown,
	/** "Destination map details." */
	val destination: GameMap,
	/** "Transition details." */
	val transition: MapTransition,
	/** "Character details." */
	val character: Character,
) : CooledAction

/** CharacterRestDataSchema — result of recovering hit points by resting. */
@Serializable
data class RestActionData(
	/** "Cooldown details" */
	override val cooldown: Cooldown,
	/** "The amount of HP restored." */
	@SerialName("hp_restored") val hpRestored: Int,
	/** "Character details." */
	val character: Character,
) : CooledAction

/** EquipmentTransactionSchema — result shared by equip and unequip actions. */
@Serializable
data class EquipActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Items details." */
	val items: List<EquipmentItem>,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** UseItemSchema — result of consuming an item. */
@Serializable
data class UseItemActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Item details." */
	val item: Item,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** DeleteItemSchema — result of destroying an item. */
@Serializable
data class DeleteItemActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Item details." */
	val item: SimpleItem,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** SkillDataSchema — result shared by gathering and crafting actions. */
@Serializable
data class SkillActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Craft details." */
	val details: SkillDetails,
	/** "Player details." */
	val character: Character,
) : CooledAction
