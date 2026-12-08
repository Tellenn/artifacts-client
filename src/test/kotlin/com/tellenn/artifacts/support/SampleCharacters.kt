package com.tellenn.artifacts.support

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer

/** Test fixture: a minimal but valid Character payload. */
fun sampleCharacter(
	name: String,
	x: Int = 0,
	y: Int = 0,
	layer: MapLayer = MapLayer.OVERWORLD,
	mapId: Int = 1,
	gold: Int = 0,
	inventory: List<InventorySlot> = emptyList(),
	weaponSlot: String = "",
): Character = Character(
	name = name,
	account = "tellenn",
	skin = "men",
	level = 1,
	xp = 0,
	maxXp = 100,
	gold = gold,
	speed = 8,
	miningLevel = 1, miningXp = 0, miningMaxXp = 100,
	woodcuttingLevel = 1, woodcuttingXp = 0, woodcuttingMaxXp = 100,
	fishingLevel = 1, fishingXp = 0, fishingMaxXp = 100,
	weaponcraftingLevel = 1, weaponcraftingXp = 0, weaponcraftingMaxXp = 100,
	gearcraftingLevel = 1, gearcraftingXp = 0, gearcraftingMaxXp = 100,
	jewelrycraftingLevel = 1, jewelrycraftingXp = 0, jewelrycraftingMaxXp = 100,
	cookingLevel = 1, cookingXp = 0, cookingMaxXp = 100,
	alchemyLevel = 1, alchemyXp = 0, alchemyMaxXp = 100,
	hp = 100, maxHp = 100, haste = 0, criticalStrike = 0, wisdom = 0, prospecting = 0, initiative = 0, threat = 0,
	attackFire = 0, attackEarth = 0, attackWater = 0, attackAir = 0,
	dmg = 0, dmgFire = 0, dmgEarth = 0, dmgWater = 0, dmgAir = 0,
	resFire = 0, resEarth = 0, resWater = 0, resAir = 0,
	x = x,
	y = y,
	layer = layer,
	mapId = mapId,
	cooldown = 0,
	weaponSlot = weaponSlot, runeSlot = "", shieldSlot = "", helmetSlot = "", bodyArmorSlot = "",
	legArmorSlot = "", bootsSlot = "", ring1Slot = "", ring2Slot = "", amuletSlot = "",
	artifact1Slot = "", artifact2Slot = "", artifact3Slot = "",
	utility1Slot = "", utility1SlotQuantity = 0, utility2Slot = "", utility2SlotQuantity = 0,
	bagSlot = "",
	task = "", taskType = "", taskProgress = 0, taskTotal = 0,
	inventoryMaxItems = 20,
	inventory = inventory,
)
