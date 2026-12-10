package com.tellenn.artifacts.pilot.achievements

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.achievement.AchievementType
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.gatheringLevel
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.pilot.CharacterRole
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

/** What one achievement objective asks the crew to do, resolved against the catalogs. */
sealed interface AchievementStep {
	/** Harvest [resourceCode]'s tile. */
	data class Gather(val resourceCode: String) : AchievementStep
	/** Fight one solo monster. */
	data class Fight(val monsterCode: String) : AchievementStep
	/** Grind one unit of [itemCode] from the monsters that drop it. */
	data class Grind(val itemCode: String) : AchievementStep
	/** Ask for a group-up on a boss dropping [itemCode]. */
	data class BossItem(val itemCode: String) : AchievementStep
	/** Ask for a group-up on [monsterCode]. */
	data class BossKill(val monsterCode: String) : AchievementStep
	/** Craft one [itemCode]. */
	data class Craft(val itemCode: String) : AchievementStep
	/** Use one [itemCode]. */
	data class Use(val itemCode: String) : AchievementStep
	/** Buy one [itemCode] from an NPC merchant. */
	data class Buy(val itemCode: String) : AchievementStep
	/** Sell one [itemCode] to an NPC merchant. */
	data class Sell(val itemCode: String) : AchievementStep
	/** Run one task cycle (task achievement and combat XP). */
	data object Task : AchievementStep
	/** Recycle one piece of equipment. */
	data object Recycle : AchievementStep
	/** Complete a seasonal offering. */
	data object Favor : AchievementStep
}

/** One planned objective: the open progress entry and the concrete step to advance it. */
data class AchievementWork(
	val objective: AchievementObjectiveProgress,
	val step: AchievementStep,
)

/**
 * Chooses which achievement objective a character works next (roadmap #15).
 *
 * Selection is capability-first and role-weighted: an objective is only
 * planned when this character can actually do it (its gathering level covers
 * the resource, its crafting level covers the recipe, the monster is soloable
 * or boss-worthy…), and among the doable ones the role's own objective types
 * come first, then the smallest remaining count (cheap wins first).
 *
 * The planner holds **in-flight claims** so two loops never work the same
 * objective at once; a claim is released when the pass ends (worked or not),
 * so a failed pass just frees it for the next one. Catalog lookups are cached
 * for the process lifetime: items, resources and monsters do not change.
 */
@Service
class AchievementPlanner(
	private val gameApi: GameApi,
	private val tracker: AchievementTracker,
) {

	/** Objective key → character working it right now. */
	private val claims = ConcurrentHashMap<String, String>()

	private val resourcesByDrop = ConcurrentHashMap<String, List<Resource>>()
	private val monstersByDrop = ConcurrentHashMap<String, List<Monster>>()
	private val monstersByCode = ConcurrentHashMap<String, Monster>()
	private val itemsByCode = ConcurrentHashMap<String, Item>()

	/** The best objective [character] can work now, claimed for it; null when none is. */
	suspend fun plan(character: Character, role: CharacterRole): AchievementWork? {
		val ordered = tracker.remaining(character)
			.filter { claims[it.key]?.let { owner -> owner != character.name } != true }
			.sortedWith(compareBy({ affinity(role, it.type) }, { it.remaining }))
		for (objective in ordered) {
			val step = resolve(character, objective) ?: continue
			if (claims.putIfAbsent(objective.key, character.name) == null) {
				return AchievementWork(objective, step)
			}
		}
		return null
	}

	/** Free the claim a finished pass held. */
	fun release(work: AchievementWork, character: String) {
		claims.remove(work.objective.key, character)
	}

	/** How much a role cares about an objective type: 0 is its own, 1 is anyone's. */
	private fun affinity(role: CharacterRole, type: AchievementType): Int = when (role) {
		CharacterRole.MINER -> if (type == AchievementType.GATHERING || type == AchievementType.NPC_SELL) 0 else 1
		CharacterRole.WOODWORKER -> if (type == AchievementType.GATHERING) 0 else 1
		CharacterRole.ALCHEMIST_COOK ->
			if (type == AchievementType.GATHERING || type == AchievementType.USE || type == AchievementType.FAVOR) 0 else 1
		CharacterRole.FIGHTER ->
			if (
				type == AchievementType.COMBAT_KILL || type == AchievementType.COMBAT_DROP ||
				type == AchievementType.COMBAT_LEVEL || type == AchievementType.TASK
			) 0 else 1
		CharacterRole.CRAFTER ->
			if (type == AchievementType.CRAFTING || type == AchievementType.RECYCLING) 0 else 1
	}

	/** Resolve one objective into a step this character can do, or null when it cannot. */
	private suspend fun resolve(character: Character, objective: AchievementObjectiveProgress): AchievementStep? {
		val target = objective.target
		return when (objective.type) {
			AchievementType.GATHERING -> target?.let { gatherStep(character, it) }
			AchievementType.COMBAT_KILL -> target?.let { killStep(it) }
			AchievementType.COMBAT_DROP -> target?.let { dropStep(it) }
			AchievementType.CRAFTING -> target?.let { craftStep(character, it) }
			AchievementType.USE -> target?.takeIf { item(it) != null }?.let { AchievementStep.Use(it) }
			AchievementType.NPC_BUY -> target?.let { AchievementStep.Buy(it) }
			AchievementType.NPC_SELL -> target?.let { AchievementStep.Sell(it) }
			AchievementType.COMBAT_LEVEL, AchievementType.TASK -> AchievementStep.Task
			AchievementType.RECYCLING -> AchievementStep.Recycle
			AchievementType.FAVOR -> AchievementStep.Favor
			AchievementType.OTHER -> null
		}
	}

	/** A resource dropping the target that this character's gathering level covers, lowest level first. */
	private suspend fun gatherStep(character: Character, itemCode: String): AchievementStep? =
		resourcesDropping(itemCode)
			.filter { character.gatheringLevel(it.skill) >= it.level }
			.minByOrNull { it.level }
			?.let { AchievementStep.Gather(it.code) }

	/** Solo monsters are fought directly; bosses go through the group-up; raid bosses are the raid scheduler's. */
	private suspend fun killStep(monsterCode: String): AchievementStep? =
		when (monster(monsterCode)?.type) {
			MonsterType.NORMAL, MonsterType.ELITE -> AchievementStep.Fight(monsterCode)
			MonsterType.BOSS -> AchievementStep.BossKill(monsterCode)
			MonsterType.RAID_BOSS, null -> null
		}

	/** Prefer a soloable dropper; a boss-only drop is still reachable through a group-up. */
	private suspend fun dropStep(itemCode: String): AchievementStep? {
		val monsters = monstersDropping(itemCode)
		return when {
			monsters.any { it.type == MonsterType.NORMAL || it.type == MonsterType.ELITE } -> AchievementStep.Grind(itemCode)
			monsters.any { it.type == MonsterType.BOSS } -> AchievementStep.BossItem(itemCode)
			else -> null
		}
	}

	/** Craft only what this character's skill level can actually make. */
	private suspend fun craftStep(character: Character, itemCode: String): AchievementStep? {
		val recipe = item(itemCode)?.craft ?: return null
		val skill = recipe.skill ?: return null
		val level = recipe.level ?: 0
		return if (character.craftLevel(skill) >= level) AchievementStep.Craft(itemCode) else null
	}

	private fun Character.craftLevel(skill: CraftSkill): Int = when (skill) {
		CraftSkill.WEAPONCRAFTING -> weaponcraftingLevel
		CraftSkill.GEARCRAFTING -> gearcraftingLevel
		CraftSkill.JEWELRYCRAFTING -> jewelrycraftingLevel
		CraftSkill.COOKING -> cookingLevel
		CraftSkill.WOODCUTTING -> woodcuttingLevel
		CraftSkill.MINING -> miningLevel
		CraftSkill.ALCHEMY -> alchemyLevel
	}

	private suspend fun item(code: String): Item? {
		itemsByCode[code]?.let { return it }
		val fetched = runCatching { gameApi.docs.items.get(code) }.getOrNull() ?: return null
		itemsByCode[code] = fetched
		return fetched
	}

	private suspend fun monster(code: String): Monster? {
		monstersByCode[code]?.let { return it }
		val fetched = runCatching { gameApi.docs.monsters.get(code) }.getOrNull() ?: return null
		monstersByCode[code] = fetched
		return fetched
	}

	/** Every resource dropping [itemCode], following pagination. */
	private suspend fun resourcesDropping(itemCode: String): List<Resource> {
		resourcesByDrop[itemCode]?.let { return it }
		val size = 100
		val first = gameApi.docs.resources.getAll(drop = itemCode, page = 1, size = size)
		val rest = (2..first.pages).flatMap { page ->
			gameApi.docs.resources.getAll(drop = itemCode, page = page, size = size).data
		}
		val all = first.data + rest
		resourcesByDrop[itemCode] = all
		return all
	}

	/** Every monster dropping [itemCode], following pagination. */
	private suspend fun monstersDropping(itemCode: String): List<Monster> {
		monstersByDrop[itemCode]?.let { return it }
		val size = 100
		val first = gameApi.docs.monsters.getAll(drop = itemCode, page = 1, size = size)
		val rest = (2..first.pages).flatMap { page ->
			gameApi.docs.monsters.getAll(drop = itemCode, page = page, size = size).data
		}
		val all = first.data + rest
		monstersByDrop[itemCode] = all
		return all
	}
}
