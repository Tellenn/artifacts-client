package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.CharacterRoster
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

/** One piece of gear the crew needs: craft [quantity] × [code] (highest [level] first). */
data class GearDemand(
	val code: String,
	val quantity: Int,
	val level: Int,
)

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
 * crew's current-tier gear, and the cheapest-in-time grind — from the item
 * catalog, the crafter's skill levels and the [MaterialCostEstimator]. Pure
 * planning: it never moves or crafts anything.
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

	/** The crafter's three progression skills. */
	private val skills = listOf(
		CraftSkill.WEAPONCRAFTING,
		CraftSkill.GEARCRAFTING,
		CraftSkill.JEWELRYCRAFTING,
	)

	/**
	 * The crew's gear needs (part 1): for every crew character and every
	 * equipment slot, the best craftable item of the character's **current
	 * level bracket** (1-4, 5-9, 10-14, …) that beats what is equipped
	 * there. "Best" is for the member: the fighter ranks by combat effects,
	 * everyone else by wisdom (crafting AND gathering XP scale with it),
	 * with item level as the tie-break. Demands are deduped per code (two
	 * crew members needing the same item → one demand ×2), highest level
	 * first.
	 */
	suspend fun gearNeeds(crafter: Character, crew: List<Character>): List<GearDemand> {
		val catalog = catalog(skills)
		val items = mutableMapOf<String, Item>()
		val demands = mutableListOf<GearDemand>()

		for (member in crew) {
			val bracket = bracket(member.level)
			val score = scorer(member)
			for (slot in slots) {
				val equippedCode = slot.equipped(member)
				val equipped = equippedCode.takeIf { it.isNotBlank() }?.let { item(it, items) }
				val best = catalog
					.filter { it.type == slot.type && it.level in bracket && craftableBy(crafter, it) }
					.maxWithOrNull(compareBy<Item> { score(it) }.thenBy { it.level })
					?: continue
				if (equipped == null || beats(best, equipped, score)) {
					demands += GearDemand(best.code, quantity = 1, level = best.level)
				}
			}
		}

		return demands
			.groupBy { it.code }
			.map { (code, same) -> GearDemand(code, same.size, same.first().level) }
			.sortedByDescending { it.level }
	}

	/**
	 * The grind ranking (part 2): every recipe of the three skills the
	 * crafter can make with positive XP. The **lowest crafting skill comes
	 * first** (it is the crew's bottleneck, the same level [CraftingBenchmark]
	 * watches), then XP per estimated second within a skill decides: the craft
	 * cooldown plus each material unit's acquisition time, so a chicken wing is
	 * pricier than a copper bar, and the ranking knows it.
	 */
	suspend fun grindChoices(crafter: Character): List<GrindCandidate> = grindChoices(crafter, skills)

	/**
	 * The same ranking for any [skills] of a character: the alchemist's
	 * cooking and alchemy leveling (#21) reuses it, one skill at a time.
	 */
	suspend fun grindChoices(character: Character, skills: List<CraftSkill>): List<GrindCandidate> =
		catalog(skills)
			.filter { craftableBy(character, it) }
			.mapNotNull { item ->
				val recipe = item.craft ?: return@mapNotNull null
				val skill = recipe.skill ?: return@mapNotNull null
				val units = recipe.items.sumOf { it.quantity }
				val xp = CraftXp.perCraft(recipe.level ?: item.level, character.skillLevel(skill), units, character.wisdom)
				if (xp <= 0) return@mapNotNull null
				val seconds = CRAFT_SECONDS + recipe.items.sumOf {
					it.quantity * costs.secondsPerUnit(it.code)
				}
				Ranked(GrindCandidate(item.code, xp, seconds), character.skillLevel(skill))
			}
			// The lowest skill is the bottleneck: level it before the richer ones.
			.sortedWith(compareBy<Ranked> { it.skillLevel }.thenByDescending { it.candidate.xpPerSecond })
			.map { it.candidate }

	/** A grind candidate with the crafter's level in its skill, for the bottleneck-first ranking. */
	private data class Ranked(val candidate: GrindCandidate, val skillLevel: Int)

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

	/**
	 * What a crew member values in gear: combat effects for the fighter,
	 * wisdom for everyone else (crafting and gathering XP scale with it).
	 */
	private fun scorer(member: Character): (Item) -> Int =
		if (CharacterRoster.byName(member.name)?.role == CharacterRole.FIGHTER) GearScoring::combat else GearScoring::wisdom

	/** True when [candidate] is better for the wearer than [equipped]: more of what they value, then the higher level. */
	private fun beats(candidate: Item, equipped: Item, score: (Item) -> Int): Boolean =
		score(candidate) > score(equipped) ||
			(score(candidate) == score(equipped) && candidate.level > equipped.level)

	private suspend fun item(code: String, cache: MutableMap<String, Item>): Item =
		cache.getOrPut(code) { gameApi.docs.items.get(code) }

	/** A character's current gear tier: 1-4, 5-9, 10-14, … (the XP brackets). */
	private fun bracket(level: Int): IntRange =
		if (level < 5) 1..4 else level / 5 * 5..level / 5 * 5 + 4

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
	}
}
