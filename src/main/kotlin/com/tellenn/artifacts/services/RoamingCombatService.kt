package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.simulation.BattleEngine
import com.tellenn.artifacts.simulation.EquippedPotion
import com.tellenn.artifacts.simulation.utilityStacks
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
 *     recover (food, then rest) below [REST_HP_RATIO] of max HP,
 *     fight ([CombatService.fight])
 *     until [quantity] units are carried, banking a full bag
 *     ([MovementService.moveToNearestAvailableBank]) and walking back;
 *  4. bank everything at the nearest bank and return the post-bank data.
 *
 * The simulation gate runs on the given snapshot, the character's equipped
 * utility potions (resolved from the item catalog) and the monster catalog
 * entry already fetched for the drop query: an unwinnable monster is never
 * fought, and the verdict matches the simulation endpoint's inputs.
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
	 *
	 * [onProgress] receives the post-action character after every fight and
	 * every bank trip: the caller observes the loot land and bank without
	 * trusting a shared bank delta. It cannot alter the run.
	 */
	suspend fun grind(
		character: Character,
		itemCode: String,
		quantity: Int,
		onProgress: (Character) -> Unit = {},
	): Character {
		require(quantity > 0) { "Cannot grind $quantity × \"$itemCode\": the quantity must be positive." }
		val monsters = monstersDropping(itemCode)
		check(monsters.isNotEmpty()) { "No monster drops \"$itemCode\" — there is nothing to grind." }

		val dressed = taskGear.equipCombatGear(character)
		val potions = equippedPotions(dressed)
		val target = nearestWinnable(dressed, monsters, potions)
		checkNotNull(target) {
			"No winnable monster dropping \"$itemCode\" near \"${dressed.name}\" " +
				"(needs >= $MIN_WIN_RATE% wins over $SIM_BATTLES simulated battles)."
		}
		val monsterCode = checkNotNull(target.interactions.content).code
		log.info(
			"{} grinds {} ×\"{}\": fighting \"{}\" at map {} ({},{}).",
			dressed.name, quantity, itemCode, monsterCode, target.mapId, target.x, target.y,
		)
		return grindAt(dressed, target, monsterCode, itemCode, quantity, onProgress)
	}

	/**
	 * Grind [quantity] units of [itemCode] from one specific [monsterCode] (the
	 * manual order, #12): the monster must drop the item, its nearest tile is
	 * the target, and the same simulation gate decides whether it is fought at
	 * all. Returns the post-bank character.
	 */
	suspend fun grindMonster(
		character: Character,
		monsterCode: String,
		itemCode: String,
		quantity: Int,
		onProgress: (Character) -> Unit = {},
	): Character {
		require(quantity > 0) { "Cannot grind $quantity × \"$itemCode\": the quantity must be positive." }
		val monster = gameApi.docs.monsters.get(monsterCode)
		check(monster.type == MonsterType.NORMAL || monster.type == MonsterType.ELITE) {
			"\"$monsterCode\" is ${monster.type.name.lowercase()} content, not a solo grind target."
		}
		check(monster.drops.any { it.code == itemCode }) { "\"$monsterCode\" does not drop \"$itemCode\"." }

		val dressed = taskGear.equipCombatGear(character)
		val target = checkNotNull(nearestMonsterTile(dressed, monsterCode)) {
			"The world hosts no tile with \"$monsterCode\"; cannot grind it."
		}
		check(winnable(dressed, monster, equippedPotions(dressed))) {
			"\"${dressed.name}\" cannot beat \"$monsterCode\" safely " +
				"(needs >= $MIN_WIN_RATE% wins over $SIM_BATTLES simulated battles)."
		}
		log.info(
			"{} grinds {} ×\"{}\": fighting \"{}\" at map {} ({},{}).",
			dressed.name, quantity, itemCode, monsterCode, target.mapId, target.x, target.y,
		)
		return grindAt(dressed, target, monsterCode, itemCode, quantity, onProgress)
	}

	/**
	 * One fight against a specific monster (the manual order, #12): dress,
	 * gate, travel, rest when wounded, fight once, bank the loot. Returns the
	 * post-bank character.
	 */
	suspend fun fightOnce(character: Character, monsterCode: String): Character {
		val monster = gameApi.docs.monsters.get(monsterCode)
		check(monster.type == MonsterType.NORMAL || monster.type == MonsterType.ELITE) {
			"\"$monsterCode\" is ${monster.type.name.lowercase()} content, not a solo fight target."
		}
		var current = taskGear.equipCombatGear(character)
		val target = checkNotNull(nearestMonsterTile(current, monsterCode)) {
			"The world hosts no tile with \"$monsterCode\"; cannot fight it."
		}
		check(winnable(current, monster, equippedPotions(current))) {
			"\"${current.name}\" cannot beat \"$monsterCode\" safely " +
				"(needs >= $MIN_WIN_RATE% wins over $SIM_BATTLES simulated battles)."
		}
		current = movement.travelTo(current, target)
		current = restIfWounded(current)
		current = combat.fight(current)
		current = movement.moveToNearestAvailableBank(current)
		return bank.depositAll(current)
	}

	/**
	 * The shared grind loop at [target] (hosting [monsterCode]): fight while the
	 * bag has room, bank a full bag, walk back, until [quantity] of [itemCode]
	 * is banked or carried. Ends banked.
	 */
	private suspend fun grindAt(
		character: Character,
		target: GameMap,
		monsterCode: String,
		itemCode: String,
		quantity: Int,
		onProgress: (Character) -> Unit,
	): Character {
		var current = character
		// Already carrying the quota (an interrupted pass, a leftover bag): the
		// trip to the monster would be wasted, go straight to the bank.
		if (carried(current, itemCode) < quantity) current = movement.travelTo(current, target)
		var banked = 0
		var dryBags = 0
		while (banked + carried(current, itemCode) < quantity) {
			if (!InventoryFill.isNearFull(current)) {
				current = restIfWounded(current)
				current = combat.fight(current)
				onProgress(current)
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
			onProgress(current)
			if (banked + carried(current, itemCode) >= quantity) break
			current = movement.travelTo(current, target)
		}
		current = movement.moveToNearestAvailableBank(current)
		current = bank.depositAll(current)
		onProgress(current)
		return current
	}

	/**
	 * The nearest monster tile (same layer first, then Manhattan distance)
	 * whose monster is a roam target and passes the simulation gate, or null.
	 */
	private suspend fun nearestWinnable(
		character: Character,
		monsters: List<Monster>,
		potions: List<EquippedPotion>,
	): GameMap? {
		val roamTargets = monsters
			.filter { it.type == MonsterType.NORMAL || it.type == MonsterType.ELITE }
			.associateBy { it.code }
		if (roamTargets.isEmpty()) return null

		val tiles = monsterTiles(character).filter { it.interactions.content?.code in roamTargets }

		for (tile in tiles.take(MAX_CANDIDATES)) {
			val monster = roamTargets.getValue(checkNotNull(tile.interactions.content).code)
			if (winnable(character, monster, potions)) return tile
			log.info(
				"{}: \"{}\" (level {}) is not a safe grind target — trying the next nearest.",
				character.name, monster.code, monster.level,
			)
		}
		return null
	}

	/** Every monster tile, nearest first (same layer first, then Manhattan distance). */
	private suspend fun monsterTiles(character: Character): List<GameMap> =
		world.world().tilesById.values
			.filter { it.interactions.content?.type == MapContentType.MONSTER }
			.sortedWith(
				compareBy({ it.layer != character.layer }, { abs(it.x - character.x) + abs(it.y - character.y) }),
			)

	/** The nearest tile hosting [monsterCode], or null when the world has none. */
	private suspend fun nearestMonsterTile(character: Character, monsterCode: String): GameMap? =
		monsterTiles(character).firstOrNull { it.interactions.content?.code == monsterCode }

	/** The character's equipped utility potions, decoded from the item catalog. */
	private suspend fun equippedPotions(character: Character): List<EquippedPotion> =
		character.utilityStacks().map { (code, quantity) ->
			EquippedPotion.fromItem(gameApi.docs.items.get(code), quantity)
		}

	/** The simulator's verdict on one monster: the [MIN_WIN_RATE] gate with the fight's real inputs. */
	private suspend fun winnable(
		character: Character,
		monster: Monster,
		potions: List<EquippedPotion>,
	): Boolean {
		val report = BattleEngine.runSimulation(
			character = character,
			monster = monster,
			potions = potions,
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

	/** Recover (food, then rest) until back above [REST_HP_RATIO] of max HP. */
	private suspend fun restIfWounded(character: Character): Character {
		var current = character
		while (current.hp < REST_HP_RATIO * current.maxHp) {
			log.info("{} is at {}/{} HP — recovering before the next fight.", current.name, current.hp, current.maxHp)
			current = combat.recover(current)
		}
		return current
	}

	/** How many units of [itemCode] the character carries (summed across slots). */
	private fun carried(character: Character, itemCode: String): Int = InventoryFill.carried(character, itemCode)

	companion object {
		/**
		 * Battles the gate runs: the local engine is cheap, and a 30-battle
		 * sample flipped a ~90% fighter below the threshold often enough to
		 * blacklist a killable monster, so the sample is big enough to be stable.
		 */
		private const val SIM_BATTLES = 200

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
