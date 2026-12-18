package com.tellenn.artifacts.advisor

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.support.sampleCharacter

/** Test fixture: a catalog item, equipment by default. */
fun advisorItem(
	code: String,
	type: String = "weapon",
	subtype: String = "",
	effects: List<SimpleEffect> = emptyList(),
	craft: Craft? = null,
	level: Int = 1,
): Item = Item(
	name = code.replace('_', ' '),
	code = code,
	level = level,
	type = type,
	subtype = subtype,
	description = "A scripted item.",
	tradeable = true,
	effects = effects,
	craft = craft,
)

/** Test fixture: a one-output recipe taking [materials] as (code, quantity), default skill and level. */
fun recipe(vararg materials: Pair<String, Int>): Craft = craftRecipe(materials = materials.toMap())

/** Test fixture: a recipe with an explicit skill, level and materials. */
fun craftRecipe(
	skill: CraftSkill = CraftSkill.WEAPONCRAFTING,
	level: Int = 1,
	materials: Map<String, Int> = emptyMap(),
): Craft = Craft(
	skill = skill,
	level = level,
	items = materials.map { SimpleItem(it.key, it.value) },
	quantity = 1,
)

fun attack(value: Int, element: String = "fire") = SimpleEffect("attack_$element", value, "Attack.")

fun resistance(value: Int, element: String = "fire") = SimpleEffect("res_$element", value, "Resistance.")

/** Test fixture: a fightable monster, normal by default. */
fun advisorMonster(
	code: String = "chicken",
	type: MonsterType = MonsterType.NORMAL,
	hp: Int = 150,
	attackFire: Int = 10,
	resFire: Int = 0,
): Monster = Monster(
	name = code.replaceFirstChar { it.uppercase() },
	code = code,
	level = 1,
	type = type,
	hp = hp,
	attackFire = attackFire,
	attackEarth = 0,
	attackWater = 0,
	attackAir = 0,
	resFire = resFire,
	resEarth = 0,
	resWater = 0,
	resAir = 0,
	criticalStrike = 0,
	initiative = 0,
	minGold = 1,
	maxGold = 2,
	drops = emptyList(),
)

/** Test fixture: a crew member with the shared minimal payload, overridable. */
fun advisorCharacter(name: String = "Cloud"): Character = sampleCharacter(name = name)

/** A deterministic evaluator: [verdict] maps one candidate to (wins, mean turns). */
fun stubEvaluator(
	verdict: (LoadoutCandidate) -> Pair<Int, Double> = { 30 to 5.0 },
): BattleEvaluator = BattleEvaluator { candidate, _, _, _ ->
	val (wins, turns) = verdict(candidate)
	CandidateOutcome(candidate, battles = WinGate.BATTLES, wins = wins, meanTurns = turns)
}

/** A pool entry built directly, bypassing the catalog: for search and ranking tests. */
fun candidate(
	code: String,
	slot: String? = "weapon",
	craftableNow: Boolean = true,
	quantity: Int = 1,
	level: Int = 1,
): CraftCandidate = CraftCandidate(
	item = advisorItem(code, type = if (slot == null) "utility" else slot, subtype = if (slot == null) "potion" else "", level = level),
	slot = slot,
	replaces = null,
	availability = ItemAvailability(known = true, stock = emptyMap(), missing = if (craftableNow) emptyMap() else mapOf("copper_ore" to 2)),
	quantity = quantity,
	skillReady = craftableNow,
)
