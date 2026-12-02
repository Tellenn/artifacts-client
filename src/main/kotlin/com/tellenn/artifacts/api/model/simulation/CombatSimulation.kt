package com.tellenn.artifacts.api.model.simulation

import com.tellenn.artifacts.api.model.combat.CombatResult
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** FakeCharacterSchema — a character loadout used by fight simulations. */
@Serializable
data class FakeCharacter(
	val level: Int,
	@SerialName("weapon_slot") val weaponSlot: String? = null,
	@SerialName("rune_slot") val runeSlot: String? = null,
	@SerialName("shield_slot") val shieldSlot: String? = null,
	@SerialName("helmet_slot") val helmetSlot: String? = null,
	@SerialName("body_armor_slot") val bodyArmorSlot: String? = null,
	@SerialName("leg_armor_slot") val legArmorSlot: String? = null,
	@SerialName("boots_slot") val bootsSlot: String? = null,
	@SerialName("ring1_slot") val ring1Slot: String? = null,
	@SerialName("ring2_slot") val ring2Slot: String? = null,
	@SerialName("amulet_slot") val amuletSlot: String? = null,
	@SerialName("artifact1_slot") val artifact1Slot: String? = null,
	@SerialName("artifact2_slot") val artifact2Slot: String? = null,
	@SerialName("artifact3_slot") val artifact3Slot: String? = null,
	@SerialName("utility1_slot") val utility1Slot: String? = null,
	@SerialName("utility1_slot_quantity") val utility1SlotQuantity: Int = 1,
	@SerialName("utility2_slot") val utility2Slot: String? = null,
	@SerialName("utility2_slot_quantity") val utility2SlotQuantity: Int = 1,
)

/** CombatSimulationRequestSchema — loadouts, monster and iteration count for a simulation. */
@Serializable
data class CombatSimulationRequest(
	val characters: List<FakeCharacter>,
	val monster: String,
	val iterations: Int,
)

/** CombatSimulationDataSchema — aggregate fight simulation results. */
@Serializable
data class CombatSimulationData(
	val results: List<CombatResult>,
	val wins: Int,
	val losses: Int,
	val winrate: Double,
)
