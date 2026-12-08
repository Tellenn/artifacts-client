package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.simulation.BattleEngine
import com.tellenn.artifacts.world.WorldGraphProvider
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import kotlin.math.abs

/**
 * Roaming combat (roadmap #8, the `fight-at-nearest` follow-up): grind a
 * material by fighting the nearest monster that drops it.
 *
 * One [grind] run:
 *  1. resolve the monsters dropping [itemCode] (`GET /monsters?drop=`);
 *  2. walk the pre-rendered world graph from the character outward
 *     (same layer first, then Manhattan distance) and keep the nearest
 *     monster tile whose monster the local battle simulator clears at
 *     [MIN_WIN_RATE] over [SIM_BATTLES] battles (bosses are never roam
 *     targets — they are group content, #4/#9);
 *  3. travel to the tile ([MovementService.travelTo] — exact routing),
 *     rest below [REST_HP_RATIO] of max HP, fight ([CombatService.fight])
 *     until [quantity] units are carried, banking a full bag
 *     ([MovementService.moveToNearestAvailableBank]) and walking back;
 *  4. bank everything at the nearest bank and return the post-bank data.
 *
 * The simulation gate runs on the given snapshot plus the catalog entries
 * already fetched for the drop query — no extra API calls, and an unwinnable
 * monster is never fought.
 *
 * **High-level: it never calls the game action API itself**, only the
 * low-level services ([MovementService], [CombatService], [BankService],
 * [TaskGearService]) plus the simulator stack for the gate.
 */
@Service
class RoamingCombatService(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val combat: CombatService,
	private val bank: BankService,
	private val taskGear: TaskGearService,
	private val world: WorldGraphProvider,
) {

	private val log = LoggerFactory.getLogger(RoamingCombatService::class.java)

	/**
	 * Grind [quantity] units of [itemCode] for [character]: fight the nearest
	 * winnable monster dropping it, banking bags as they fill, and end at the
	 * bank with everything deposited. Returns the post-bank character.
	 */
	suspend fun grind(character: Character, itemCode: String, quantity: Int): Character {
		require(quantity > 0) { "Cannot grind $quantity × \"$itemCode\": the quantity must be positive." }
		val monsters = monstersDropping(itemCode)
		check(monsters.isNotEmpty()) { "No monster drops \"$itemCode\" — there is nothing to grind." }

		var current = taskGear.equipCombatGear(character)
		val target = nearestWinnable(current, monsters)
		checkNotNull(target) {
			"No winnable monster dropping \"$itemCode\" near \"${current.name}\" " +
				"(needs >= $MIN_WIN_RATE% wins over $SIM_BATTLES simulated battles)."
		}
		val monsterCode = checkNotNull(target.interactions.content).code
		log.info(
			"{} grinds {} ×\"{}\": fighting \"{}\" at map {} ({},{}).",
			current.name, quantity, itemCode, monsterCode, target.mapId, target.x, target.y,
		)

		current = movement.travelTo(current, target)
		var banked = 0
		var dryBags = 0
		while (banked + carried(current, itemCode) < quantity) {
			if (!isFull(current)) {
				current = restIfWounded(current)
				current = combat.fight(current)
				continue
			}
			val inBag = carried(current, itemCode)
			if (inBag == 0) {
				dryBags += 1
				check(dryBags < MAX_DRY_BAGS) {
					"\"${current.name}\" filled $MAX_DRY_BAGS bags without a single \"$itemCode\" " +
						"from \"$monsterCode\" — the drop is not coming; stopping the grind."
				}
			} else {
				dryBags = 0
				banked += inBag
			}
			current = movement.moveToNearestAvailableBank(current)
			current = bank.depositAll(current, depositGold = false)
			if (banked + carried(current, itemCode) >= quantity) break
			current = movement.travelTo(current, target)
		}
		current = movement.moveToNearestAvailableBank(current)
		return bank.depositAll(current)
	}

	/**
	 * The nearest monster tile (same layer first, then Manhattan distance)
	 * whose monster is a roam target and passes the simulation gate, or null.
	 */
	private suspend fun nearestWinnable(character: Character, monsters: List<Monster>): GameMap? {
		val roamTargets = monsters
			.filter { it.type == MonsterType.NORMAL || it.type == MonsterType.ELITE }
			.associateBy { it.code }
		if (roamTargets.isEmpty()) return null

		val tiles = world.world().tilesById.values
			.filter { tile ->
				val content = tile.interactions.content
				content != null && content.type == MapContentType.MONSTER && content.code in roamTargets
			}
			.sortedWith(
				compareBy({ it.layer != character.layer }, { abs(it.x - character.x) + abs(it.y - character.y) }),
			)

		for (tile in tiles.take(MAX_CANDIDATES)) {
			val monster = roamTargets.getValue(checkNotNull(tile.interactions.content).code)
			if (winnable(character, monster)) return tile
			log.info(
				"{}: \"{}\" (level {}) is not a safe grind target — trying the next nearest.",
				character.name, monster.code, monster.level,
			)
		}
		return null
	}

	/** The simulator's verdict on one monster: the [MIN_WIN_RATE] gate, no extra API calls. */
	private suspend fun winnable(character: Character, monster: Monster): Boolean {
		val report = BattleEngine.runSimulation(
			character = character,
			monster = monster,
			potions = emptyList(),
			iterations = SIM_BATTLES,
		)
		log.info(
			"Grind gate: {} vs \"{}\" (level {}) — {}% wins over {} battles (needs >= {}%).",
			character.name, monster.code, monster.level, report.winRate, SIM_BATTLES, MIN_WIN_RATE,
		)
		return report.winRate >= MIN_WIN_RATE
	}

	/** Every monster dropping [itemCode], following /monsters pagination. */
	private suspend fun monstersDropping(itemCode: String): List<Monster> {
		val size = 100
		val first = gameApi.docs.monsters.getAll(drop = itemCode, page = 1, size = size)
		val remaining = (2..first.pages).flatMap { page ->
			gameApi.docs.monsters.getAll(drop = itemCode, page = page, size = size).data
		}
		return first.data + remaining
	}

	/** Rest until back above [REST_HP_RATIO] of max HP (one rest heals to full). */
	private suspend fun restIfWounded(character: Character): Character {
		var current = character
		while (current.hp < REST_HP_RATIO * current.maxHp) {
			log.info("{} is at {}/{} HP — resting before the next fight.", current.name, current.hp, current.maxHp)
			current = combat.rest(current)
		}
		return current
	}

	private fun isFull(character: Character): Boolean =
		character.inventory.count { it.isOccupied } >= character.inventoryMaxItems

	/** How many units of [itemCode] the character carries (summed across slots). */
	private fun carried(character: Character, itemCode: String): Int =
		character.inventory.filter { it.isOccupied && it.code == itemCode }.sumOf { it.quantity }

	companion object {
		/** Battles the gate runs; the local engine is cheap and needs no API calls. */
		private const val SIM_BATTLES = 30

		/** Minimum simulated win rate (percent) to fight a monster. */
		private const val MIN_WIN_RATE = 90.0

		/** Below this fraction of max HP, the fighter rests before fighting again. */
		private const val REST_HP_RATIO = 0.55

		/** Nearest tiles simulated before giving up on the grind (API-free, but bounded). */
		private const val MAX_CANDIDATES = 20

		/** Full bags in a row without a single target drop before the grind fails loudly. */
		private const val MAX_DRY_BAGS = 3
	}
}
