package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.gatheringLevel
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.shared.CraftSkill
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt

/**
 * The crafting XP formula (Season 9, pinned from
 * docs.artifactsmmo.com/concepts/skills):
 *
 * `XP = Round((XP_base + (itemLevel / playerLevel) × coefficient) × craftingMultiplier × levelPenalty × wisdomBonus)`
 *
 * where the crafting multiplier is
 * `Clamp(0.2832 + 0.2171 × √Max(1, materialUnits), 0.50, 1.55)` for
 * weapon/gear/jewelry crafting, and the level penalty is 1.0 for up to 10
 * skill levels above the recipe, 0 beyond.
 */
object CraftXp {

	/** XP for one craft: a [recipeLevel] recipe made at skill level [skillLevel], consuming [materialUnits] material units. */
	fun perCraft(recipeLevel: Int, skillLevel: Int, materialUnits: Int, wisdom: Int = 0): Int {
		val skill = max(1, skillLevel)
		val (base, coefficient) = when (recipeLevel) {
			in 0..4 -> 50 to 25
			in 5..9 -> 100 to 30
			in 10..14 -> 200 to 35
			in 15..19 -> 325 to 40
			in 20..24 -> 450 to 45
			in 25..29 -> 550 to 50
			in 30..34 -> 650 to 55
			in 35..39 -> 750 to 60
			in 40..44 -> 850 to 65
			else -> 1000 to 70
		}
		val craftingMultiplier = (0.2832 + 0.2171 * sqrt(max(1, materialUnits).toDouble()))
			.coerceIn(0.50, 1.55)
		val levelPenalty = if (skill - recipeLevel > 10) 0.0 else 1.0
		val wisdomBonus = 1 + wisdom * 0.001
		return round((base + recipeLevel.toDouble() / skill * coefficient) * craftingMultiplier * levelPenalty * wisdomBonus).toInt()
	}
}

/**
 * One piece of gear the bank's stock is missing: craft [quantity] × [code]
 * (highest [level] first, [rare]-material recipes last). [quantity] is what
 * the stock still lacks: two of a plain combat weapon, one of anything else.
 */
data class GearDemand(
	val code: String,
	val quantity: Int,
	val level: Int,
	/** The recipe chain needs a task-only material: the stock never holds more than one. */
	val rare: Boolean = false,
)

/**
 * The item-level window a skill's gear stock targets: the five levels below
 * the skill's current five-level bracket plus the bracket's first level. The
 * examples are the owner's own rule: skill 12 → item levels 5-10, skill 18 →
 * 10-15. Below level 5 the whole reachable ladder is the window.
 */
fun craftLevelWindow(skillLevel: Int): IntRange {
	if (skillLevel < 5) return 1..skillLevel
	val bracketStart = skillLevel / 5 * 5
	return (bracketStart - 5).coerceAtLeast(1)..bracketStart
}

/**
 * A grind candidate: one craft of [code] grants [xpPerCraft] XP and costs
 * about [secondsPerCraft] seconds of estimated work — craft cooldown plus
 * each material unit's acquisition time. "Cheapest in time" = highest
 * [xpPerSecond].
 */
data class GrindCandidate(
	val code: String,
	val xpPerCraft: Int,
	val secondsPerCraft: Double,
) {
	val xpPerSecond: Double get() = xpPerCraft / secondsPerCraft
}

/**
 * The crafter's brain (roadmap #3, Renoir): decides WHAT to craft — the
 * bank's gear stock and the cheapest-in-time grind — from the item catalog,
 * the crafter's skill levels and the [MaterialCostEstimator]. Pure planning:
 * it never moves or crafts anything.
 */
@Service
class CraftPlanner(
	private val gameApi: GameApi,
	private val costs: MaterialCostEstimator,
) {

	/** An equipment slot and the item type that fills it. */
	private data class Slot(val type: String, val equipped: (Character) -> String)

	private val slots = listOf(
		Slot("weapon") { it.weaponSlot },
		Slot("helmet") { it.helmetSlot },
		Slot("body_armor") { it.bodyArmorSlot },
		Slot("leg_armor") { it.legArmorSlot },
		Slot("boots") { it.bootsSlot },
		Slot("shield") { it.shieldSlot },
		Slot("ring") { it.ring1Slot },
		Slot("ring") { it.ring2Slot },
		Slot("amulet") { it.amuletSlot },
	)

	/** The item types the gear stock covers (tools are weapons too). */
	private val gearTypes = slots.map { it.type }.toSet()

	/** The crafter's three progression skills. */
	private val skills = listOf(
		CraftSkill.WEAPONCRAFTING,
		CraftSkill.GEARCRAFTING,
		CraftSkill.JEWELRYCRAFTING,
	)

	/**
	 * The crafter's leveling priority inside a five-level bracket: weapons,
	 * then armor (gearcrafting), then jewelry. The owner's rule, pinned by
	 * his examples: w15/a12/j12 levels armor (the 12 bracket before the 15),
	 * w12/a11/j10 levels weapons (all in one bracket, priority decides).
	 */
	private val craftPriority = listOf(
		CraftSkill.WEAPONCRAFTING,
		CraftSkill.GEARCRAFTING,
		CraftSkill.JEWELRYCRAFTING,
	)

	/**
	 * The bank's gear stock (part 1): every equipment item the crafter can
	 * make **around his craft level** ([craftLevelWindow] on the recipe's
	 * skill), up to its [stockTarget] (two copies of a plain combat weapon,
	 * one of everything else), minus what the crew already owns (bank stock
	 * plus what is worn). Items whose recipe chain needs a task-only material
	 * are marked [GearDemand.rare] and come last.
	 *
	 * Order: **weapons first** (a weapon is the fighter's damage, so arming
	 * him unlocks the monster drops the rest of the stock waits on), then
	 * highest level first.
	 *
	 * [bankStock] is the account bank; the crew's equipped pieces count as
	 * owned too, so a worn item is never re-crafted.
	 */
	suspend fun gearNeeds(
		crafter: Character,
		crew: List<Character>,
		bankStock: Map<String, Int> = emptyMap(),
	): List<GearDemand> {
		val catalog = catalog(skills)
		val owned = bankStock.toMutableMap()
		for (member in crew) for (slot in slots) {
			val code = slot.equipped(member)
			if (code.isNotBlank()) owned.merge(code, 1, Int::plus)
		}

		val demands = mutableListOf<Pair<Item, GearDemand>>()
		for (item in catalog.distinctBy { it.code }) {
			if (item.type !in gearTypes) continue
			val recipe = item.craft ?: continue
			val skill = recipe.skill ?: continue
			if (!craftableBy(crafter, item)) continue
			if ((recipe.level ?: item.level) !in craftLevelWindow(crafter.skillLevel(skill))) continue
			val rare = requiresRareMaterial(item)
			val missing = stockTarget(item, rare) - (owned[item.code] ?: 0)
			if (missing > 0) demands += item to GearDemand(item.code, quantity = missing, level = item.level, rare = rare)
		}
		return demands
			.sortedWith(
				compareBy<Pair<Item, GearDemand>> { it.second.rare }
					.thenBy { stockRank(it.first) }
					.thenByDescending { it.second.level }
					.thenBy { it.second.code },
			)
			.map { it.second }
	}

	/**
	 * How many copies of [item] the stock keeps: [PLAIN_WEAPON_STOCK] of a
	 * combat weapon whose recipe chain needs no task-only material (the
	 * owner's rule: a spare is cheap and saves a whole craft round-trip), one
	 * of everything else. [rare] items stay at one whatever their type.
	 */
	private fun stockTarget(item: Item, rare: Boolean): Int =
		if (!rare && isCombatWeapon(item)) PLAIN_WEAPON_STOCK else 1

	/**
	 * Whether [item] arms a fighter: a combat weapon. Tools share the
	 * `weapon` type upstream (a pickaxe is a weapon with subtype `tool`) but
	 * arm nobody.
	 */
	private fun isCombatWeapon(item: Item): Boolean = item.type == "weapon" && item.subtype != "tool"

	/**
	 * The stock's ordering rank: combat weapons before every other gear
	 * type. The fighter's damage comes from his weapon, so it is what lets
	 * the crew farm the monster materials the rest of the stock needs.
	 */
	private fun stockRank(item: Item): Int = if (isCombatWeapon(item)) 0 else 1

	/**
	 * Whether [item]'s recipe chain needs a material only tasks hand out
	 * (subtype `task`, e.g. `magical_cure`) — **the owner's doctrine
	 * (2026-12)**: such an item cost task coins to make, so it is equipment
	 * for the crew and is never recycled, sold or ground for XP; it is
	 * crafted for the stock only, from materials the bank already holds.
	 * Answers memoized per item code (the catalog is static per process).
	 */
	suspend fun requiresRareMaterial(item: Item): Boolean {
		rareChains[item.code]?.let { return it }
		val rare = requiresRareMaterial(item, mutableMapOf(), emptySet())
		rareChains[item.code] = rare
		return rare
	}

	/** Rare-chain answers, cached: the catalog is static per process. */
	private val rareChains = ConcurrentHashMap<String, Boolean>()

	/**
	 * The uncached chain walk behind [requiresRareMaterial].
	 */
	private suspend fun requiresRareMaterial(
		item: Item,
		cache: MutableMap<String, Item>,
		seen: Set<String> = emptySet(),
	): Boolean {
		if (item.code in seen) return false
		val recipe = item.craft ?: return false
		return recipe.items.any { material ->
			val details = cache.getOrPut(material.code) { gameApi.docs.items.get(material.code) }
			details.subtype in RARE_SUBTYPES || requiresRareMaterial(details, cache, seen + item.code)
		}
	}

	/**
	 * The grind ranking (part 2): every recipe of the three skills the
	 * crafter can make with positive XP — **except task-material recipes**
	 * ([requiresRareMaterial]): a rare item is equipment for the crew, so it
	 * is never crafted for XP and recycled (the owner's doctrine, 2026-12).
	 * The **lowest five-level bracket comes first** (`skillLevel / 5`: keep
	 * the three crafts within one bracket before pushing any of them
	 * further), then the [craftPriority] order inside a bracket (weapons,
	 * armor, jewelry), then XP per estimated second: the craft cooldown plus
	 * each material unit's acquisition time, so a chicken wing is pricier
	 * than a copper bar, and the ranking knows it.
	 */
	suspend fun grindChoices(crafter: Character): List<GrindCandidate> =
		grindChoices(crafter, skills, priority = craftPriority)

	/**
	 * The same ranking for any [skills] of a character, balanced on the exact
	 * skill level (the lowest comes first): the alchemist's cooking and
	 * alchemy leveling (#21) reuses it, one skill at a time.
	 *
	 * [stock] is the shared bank: a material the bank already holds is priced
	 * as a withdrawal, not as a gather, so a bank-paid recipe ranks first.
	 */
	suspend fun grindChoices(
		character: Character,
		skills: List<CraftSkill>,
		stock: Map<String, Int> = emptyMap(),
	): List<GrindCandidate> =
		grindChoices(character, skills, priority = emptyList(), stock = stock)

	private suspend fun grindChoices(
		character: Character,
		skills: List<CraftSkill>,
		priority: List<CraftSkill>,
		stock: Map<String, Int> = emptyMap(),
	): List<GrindCandidate> =
		catalog(skills)
			.filter { craftableBy(character, it) }
			// Task-material recipes are never leveled on: the crafted piece is
			// equipment, and recycling it back would burn the task coins it cost.
			.filterNot { requiresRareMaterial(it) }
			.mapNotNull { ranked(character, it, stock) }
			.sortedWith(
				if (priority.isEmpty()) {
					compareBy<Ranked> { it.skillLevel }.thenByDescending { it.candidate.xpPerSecond }
				} else {
					compareBy<Ranked> { it.skillLevel / 5 }
						.thenBy { priority.indexOf(it.skill).let { index -> if (index < 0) priority.size else index } }
						.thenByDescending { it.candidate.xpPerSecond }
				},
			)
			.map { it.candidate }

	/**
	 * The leveling recipes of [skill] for [character]: the [grindChoices]
	 * ranking, kept to recipes whose every material a resource drops at a
	 * guaranteed rate and at a level the character's gathering covers. A
	 * gatherer job whose default product no longer teaches (the level
	 * penalty zeroes its XP) works the first one instead of looping a dead
	 * craft.
	 */
	suspend fun gatherLevelChoices(character: Character, skill: CraftSkill): List<GrindCandidate> =
		grindChoices(character, listOf(skill)).filter { candidate ->
			val recipe = gameApi.docs.items.get(candidate.code).craft ?: return@filter false
			recipe.items.isNotEmpty() && recipe.items.all { gatherable(character, it.code) }
		}

	/**
	 * The recipes of [skills] that [character] can craft and that consume
	 * [itemCode]: the alchemist's need-driven gather guard reads them to know
	 * how much of a material her own crafts could spend.
	 */
	suspend fun craftableRecipesUsing(
		character: Character,
		skills: List<CraftSkill>,
		itemCode: String,
	): List<Item> =
		catalog(skills).filter { item ->
			craftableBy(character, item) && item.craft?.items?.any { it.code == itemCode } == true
		}

	/**
	 * Whether [character] can gather [code] reliably: a resource drops it at a
	 * guaranteed rate (1) and the character's gathering level covers that
	 * resource. A rarer drop would strand the leveling loop on a full bag
	 * holding none of the material.
	 */
	private suspend fun gatherable(character: Character, code: String): Boolean {
		val resource = costs.resourceDropping(code) ?: return false
		if (character.gatheringLevel(resource.skill) < resource.level) return false
		return resource.drops.any { it.code == code && it.rate == 1 }
	}

	/**
	 * The cooking recipes [character] can cook entirely from [stock] and whose
	 * ingredients no other trade uses, best XP per estimated second first.
	 * The alchemist's cook works them in rotation: banked ingredients only
	 * cooking consumes (raw chicken, dedicated fish) become food right away,
	 * and a recipe whose XP has run out is kept too - its product is still
	 * useful food.
	 */
	suspend fun bankCookChoices(character: Character, stock: Map<String, Int>): List<GrindCandidate> =
		catalog(listOf(CraftSkill.COOKING))
			.filter { craftableBy(character, it) }
			.mapNotNull { item ->
				val recipe = item.craft ?: return@mapNotNull null
				if (!recipe.items.all { (stock[it.code] ?: 0) >= it.quantity }) return@mapNotNull null
				if (recipe.items.any { usedOutside(it.code, CraftSkill.COOKING) }) return@mapNotNull null
				ranked(character, item, allowZeroXp = true)
			}
			.sortedByDescending { it.candidate.xpPerSecond }
			.map { it.candidate }

	/** One recipe of the ranking: the candidate, its skill and the crafter's level in it. */
	private data class Ranked(val candidate: GrindCandidate, val skill: CraftSkill, val skillLevel: Int)

	/**
	 * Rank one craftable recipe for [character], or null when it grants no XP.
	 * [stock] prices banked materials as withdrawals; [allowZeroXp] keeps a
	 * food recipe that no longer teaches (its product is still useful).
	 */
	private suspend fun ranked(
		character: Character,
		item: Item,
		stock: Map<String, Int> = emptyMap(),
		allowZeroXp: Boolean = false,
	): Ranked? {
		val recipe = item.craft ?: return null
		val skill = recipe.skill ?: return null
		val units = recipe.items.sumOf { it.quantity }
		val xp = CraftXp.perCraft(recipe.level ?: item.level, character.skillLevel(skill), units, character.wisdom)
		if (xp <= 0 && !allowZeroXp) return null
		val seconds = CRAFT_SECONDS + recipe.items.sumOf {
			it.quantity * costs.secondsPerUnit(it.code, stock)
		}
		return Ranked(GrindCandidate(item.code, xp, seconds), skill, character.skillLevel(skill))
	}

	/** Recipe skills per material code, cached: the catalog is static per process. */
	private val skillsUsingMaterial = ConcurrentHashMap<String, Set<CraftSkill?>>()

	/**
	 * Whether [code] is an ingredient of at least one recipe whose skill is
	 * not [skill] (a skill-less recipe counts as another trade). The cooking
	 * policy uses it to leave ingredients another trade needs: no cooking
	 * recipe consumes them.
	 */
	suspend fun usedOutside(code: String, skill: CraftSkill): Boolean =
		recipeSkillsFor(code).any { it != skill }

	private suspend fun recipeSkillsFor(code: String): Set<CraftSkill?> {
		skillsUsingMaterial[code]?.let { return it }
		val size = 100
		val first = gameApi.docs.items.getAll(craftMaterial = code, page = 1, size = size)
		val all = first.data + (2..first.pages).flatMap { page ->
			gameApi.docs.items.getAll(craftMaterial = code, page = page, size = size).data
		}
		val skills = all.mapNotNull { it.craft }.map { it.skill }.toSet()
		skillsUsingMaterial[code] = skills
		return skills
	}

	/** The full craftable catalog of [skills], following pagination. */
	private suspend fun catalog(skills: List<CraftSkill>): List<Item> = skills.flatMap { skill ->
		val size = 100
		val first = gameApi.docs.items.getAll(craftSkill = skill, page = 1, size = size)
		val rest = (2..first.pages).flatMap { page ->
			gameApi.docs.items.getAll(craftSkill = skill, page = page, size = size).data
		}
		first.data + rest
	}

	/** True when the crafter's skill level meets the item's recipe. */
	private fun craftableBy(crafter: Character, item: Item): Boolean {
		val recipe = item.craft ?: return false
		val skill = recipe.skill ?: return false
		return (recipe.level ?: 0) <= crafter.skillLevel(skill)
	}

	private fun Character.skillLevel(skill: CraftSkill): Int = when (skill) {
		CraftSkill.WEAPONCRAFTING -> weaponcraftingLevel
		CraftSkill.GEARCRAFTING -> gearcraftingLevel
		CraftSkill.JEWELRYCRAFTING -> jewelrycraftingLevel
		CraftSkill.COOKING -> cookingLevel
		CraftSkill.WOODCUTTING -> woodcuttingLevel
		CraftSkill.MINING -> miningLevel
		CraftSkill.ALCHEMY -> alchemyLevel
	}

	companion object {
		/** "Crafting: about 5s per craft." */
		private const val CRAFT_SECONDS = 5.0

		/** Copies of each plain combat weapon the stock keeps: enough to wear one and keep a spare. */
		private const val PLAIN_WEAPON_STOCK = 2

		/** Material subtypes only tasks hand out: their recipes get one copy, never a grind. */
		private val RARE_SUBTYPES = setOf("task")
	}
}
