package com.tellenn.artifacts.pilot.achievements

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.offering.SelectedOfferingStatus
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CraftPlanner
import com.tellenn.artifacts.services.GatheringService
import com.tellenn.artifacts.services.MaterialCrafter
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.RoamingCombatService
import com.tellenn.artifacts.services.TaskManagementService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

/**
 * Executes one planned achievement step with the crew's existing low-level
 * services (roadmap #15): it never invents a new game action, it routes the
 * objective's activity to the service that already owns it (gathering, roaming
 * combat, crafting, tasks, merchant trading).
 *
 * Every branch leaves the character in a clean, known state (usually banked),
 * so the next pass starts fresh. When a step cannot be served right now (no
 * merchant tile, missing stock, no winnable monster) it logs and returns the
 * character unchanged: the objective stays open for a later pass.
 */
@Service
class AchievementWorker(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val gathering: GatheringService,
	private val roaming: RoamingCombatService,
	/** The one acquisition ladder: craft an objective's item (bank first, crew pool, gather, merchant). */
	private val crafter: MaterialCrafter,
	private val planner: CraftPlanner,
	private val tasks: TaskManagementService,
	private val merchant: MerchantService,
	private val groupUp: GroupUpService,
) {

	private val log = LoggerFactory.getLogger(AchievementWorker::class.java)
	private val items = ConcurrentHashMap<String, Item>()

	/** Advance [step] once and return the post-step character. */
	suspend fun work(character: Character, step: AchievementStep): Character = when (step) {
		is AchievementStep.Gather -> gather(character, step.resourceCode)
		is AchievementStep.Fight -> roaming.fightOnce(character, step.monsterCode)
		is AchievementStep.Grind -> roaming.grind(character, step.itemCode, 1)
		is AchievementStep.BossItem -> {
			groupUp.requestBossFor(step.itemCode, character)
			character
		}
		is AchievementStep.BossKill -> {
			groupUp.requestBoss(step.monsterCode, character)
			character
		}
		is AchievementStep.Craft -> crafter.craft(character, step.itemCode, 1) ?: character
		is AchievementStep.Use -> use(character, step.itemCode)
		is AchievementStep.Buy -> buy(character, step.itemCode)
		is AchievementStep.Sell -> sell(character, step.itemCode)
		AchievementStep.Task -> tasks.work(character)
		AchievementStep.Recycle -> recycle(character)
		AchievementStep.Favor -> favor(character)
	}

	/** One harvest at the resource's tile; a near-full bag is banked first so the harvest has room. */
	private suspend fun gather(character: Character, resourceCode: String): Character {
		var current = character
		if (gathering.isNearFull(current)) {
			current = bank.depositAll(movement.moveToNearest(current, MapContentType.BANK))
		}
		current = movement.moveToNearest(current, contentCode = resourceCode)
		return gathering.gather(current)
	}

	/**
	 * Use one unit: take it from the bag when carried, otherwise withdraw (or
	 * craft first) one at the bank, use it there, then bank the leftovers.
	 */
	private suspend fun use(character: Character, code: String): Character {
		var current = movement.moveToNearest(character, MapContentType.BANK)
		val carried = current.inventory.filter { it.isOccupied && it.code == code }.sumOf { it.quantity }
		if (carried == 0) {
			if ((bank.contents()[code] ?: 0) == 0) {
				current = crafter.craft(current, code, 1) ?: run {
					log.info("{}: \"{}\" is neither carried, banked nor craftable right now.", current.name, code)
					return current
				}
			}
			current = bank.withdraw(current, listOf(SimpleItem(code, 1)))
		}
		current = gameApi.actions.characters.use(current.name, code, 1).character
		return bank.depositAll(current)
	}

	/** One NPC purchase of the objective's item, when a merchant sells it and it is payable. */
	private suspend fun buy(character: Character, code: String): Character {
		val offer = merchant.offerFor(character, code, 1) ?: run {
			log.info("{}: no merchant sells \"{}\" right now.", character.name, code)
			return character
		}
		val shortfall = merchant.currencyShortfall(character, offer, 1)
		if (shortfall != null) {
			log.info(
				"{}: cannot buy \"{}\" yet — {} more {} needed.",
				character.name, code, shortfall.second, shortfall.first,
			)
			return character
		}
		return merchant.buy(character, offer, 1) ?: character
	}

	/** Sell one unit to a merchant that buys it, grinding one first when the bank has none. */
	private suspend fun sell(character: Character, code: String): Character {
		val npc = merchant.items(code = code).data.firstOrNull { it.sellPrice != null }?.npc ?: run {
			log.info("{}: no merchant buys \"{}\" right now.", character.name, code)
			return character
		}
		var current = character
		if ((bank.contents()[code] ?: 0) == 0) {
			val soloable = monstersDropping(code).any {
				it.type == MonsterType.NORMAL || it.type == MonsterType.ELITE
			}
			if (!soloable) {
				log.info("{}: no \"{}\" in stock and no solo monster drops it.", current.name, code)
				return current
			}
			current = roaming.grind(current, code, 1)
		}
		merchant.sellErrand(current, npc, code, 1)
		return gameApi.docs.characters.get(character.name)
	}

	/**
	 * Recycle one banked piece of equipment (the catalog says which items are
	 * recyclable), lowest level first: the crew's useful gear is the high-level
	 * stuff, so the endgame consumes the leftovers before anything needed.
	 * A piece whose recipe chain cost a task-only material is never picked
	 * (the owner's doctrine, 2026-12): it is equipment for the crew, not
	 * recycle fodder.
	 */
	private suspend fun recycle(character: Character): Character {
		val candidate = bank.contents().keys
			.mapNotNull { code -> item(code)?.takeIf { it.recyclable } }
			.filterNot { planner.requiresRareMaterial(it) }
			.minByOrNull { it.level } ?: run {
			log.info("{}: no recyclable item in the bank.", character.name)
			return character
		}
		log.info("{} recycles the leftover \"{}\" (level {}).", character.name, candidate.code, candidate.level)
		var current = movement.moveToNearest(character, MapContentType.BANK)
		current = bank.withdraw(current, listOf(SimpleItem(candidate.code, 1)))
		current = gameApi.actions.characters.recycling(current.name, candidate.code, 1).character
		return bank.depositAll(current)
	}

	/**
	 * Seasonal offering: complete an accepted one whose requirement is banked,
	 * otherwise accept the first daily offering the bank can already pay for.
	 * The altar is required for both actions.
	 */
	private suspend fun favor(character: Character): Character {
		var current = character
		val offerings = gameApi.docs.account.offerings(current.name)
		val accepted = offerings.selectedOfferings.firstOrNull { it.status == SelectedOfferingStatus.ACCEPTED }
		if (accepted != null) {
			val requirement = accepted.requirement
			if ((bank.contents()[requirement.code] ?: 0) < requirement.quantity) {
				log.info(
					"{}: the accepted offering needs {} ×\"{}\".",
					current.name, requirement.quantity, requirement.code,
				)
				return current
			}
			current = movement.moveToNearest(current, MapContentType.BANK)
			current = bank.withdraw(current, listOf(SimpleItem(requirement.code, requirement.quantity)))
			current = movement.moveToNearest(current, MapContentType.SEASONAL_ALTAR)
			return gameApi.actions.give.completeOffering(current.name, accepted.offeringId).character
		}

		val stock = bank.contents()
		val next = offerings.offerings.firstOrNull { offering ->
			offerings.selectedOfferings.none { it.offeringId == offering.id } &&
				(stock[offering.requirement.code] ?: 0) >= offering.requirement.quantity
		} ?: run {
			log.info("{}: no seasonal offering can be paid from the bank today.", current.name)
			return current
		}
		current = movement.moveToNearest(current, MapContentType.SEASONAL_ALTAR)
		return gameApi.actions.give.acceptOffering(current.name, next.id).character
	}

	private suspend fun item(code: String): Item? {
		items[code]?.let { return it }
		val fetched = runCatching { gameApi.docs.items.get(code) }.getOrNull() ?: return null
		items[code] = fetched
		return fetched
	}

	/** Every monster dropping [itemCode], following pagination. */
	private suspend fun monstersDropping(itemCode: String): List<Monster> {
		val size = 100
		val first = gameApi.docs.monsters.getAll(drop = itemCode, page = 1, size = size)
		val rest = (2..first.pages).flatMap { page ->
			gameApi.docs.monsters.getAll(drop = itemCode, page = page, size = size).data
		}
		return first.data + rest
	}
}
