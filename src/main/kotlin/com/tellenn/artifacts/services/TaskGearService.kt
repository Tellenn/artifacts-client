package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.action.EquipRequest
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.ItemSlot
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.simulation.BattleEngine
import com.tellenn.artifacts.simulation.BattleSimulator
import com.tellenn.artifacts.simulation.SimulationReport
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/** The wire name of an equipment slot, as the equip action spells it. */
val ItemSlot.wireName: String
	get() = when (this) {
		ItemSlot.WEAPON -> "weapon"
		ItemSlot.SHIELD -> "shield"
		ItemSlot.HELMET -> "helmet"
		ItemSlot.BODY_ARMOR -> "body_armor"
		ItemSlot.LEG_ARMOR -> "leg_armor"
		ItemSlot.BOOTS -> "boots"
		ItemSlot.RING1 -> "ring1"
		ItemSlot.RING2 -> "ring2"
		ItemSlot.AMULET -> "amulet"
		ItemSlot.ARTIFACT1 -> "artifact1"
		ItemSlot.ARTIFACT2 -> "artifact2"
		ItemSlot.ARTIFACT3 -> "artifact3"
		ItemSlot.UTILITY1 -> "utility1"
		ItemSlot.UTILITY2 -> "utility2"
		ItemSlot.BAG -> "bag"
		ItemSlot.RUNE -> "rune"
	}

/**
 * Equip-for-task (roadmap #8): dress each character for what it is about to
 * do, from the crew's shared bank — the gear the crafter banks gets worn.
 *
 * - [equipWisdomGear] (non-fighters): the bank's best **wisdom** item per
 *   slot — crafting AND gathering XP scale with wisdom
 *   (`1 + wisdom × 0.001`), so the whole crew grinds faster in wisdom kit.
 * - [equipFightGear] (the fighter): wisdom vs. combat, decided by the
 *   **battle simulator** against the task's monster: the wisdom set wins
 *   only when it still fights at ≥[WIN_RATE_FLOOR] **and its mean turns to
 *   win does not increase** — killing faster beats winning marginally more
 *   often; otherwise the combat-score set.
 *
 * A pass re-checks cheaply (bank read + catalog reads, no actions) and is a
 * full no-op when nothing in the bank beats what is worn.
 *
 * **High-level: it never calls the game action API itself** — only
 * [MovementService], [BankService], [EquipmentService] (equip/unequip and
 * catalog reads) and the simulator stack for the fighter's decision.
 */
@Service
class TaskGearService(
	gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val equipment: EquipmentService,
) {

	private val log = LoggerFactory.getLogger(TaskGearService::class.java)
	private val simulator = BattleSimulator(gameApi)

	/** One equipment slot: its equip name, the item type that fills it, and the worn item's code. */
	private data class GearSlot(
		val slot: ItemSlot,
		val type: String,
		val worn: (Character) -> String,
	)

	/** The gear slots we dress (equipment only — utilities and bags are not gear choices here). */
	private val slots: List<GearSlot> = listOf(
		GearSlot(ItemSlot.WEAPON, "weapon") { it.weaponSlot },
		GearSlot(ItemSlot.SHIELD, "shield") { it.shieldSlot },
		GearSlot(ItemSlot.HELMET, "helmet") { it.helmetSlot },
		GearSlot(ItemSlot.BODY_ARMOR, "body_armor") { it.bodyArmorSlot },
		GearSlot(ItemSlot.LEG_ARMOR, "leg_armor") { it.legArmorSlot },
		GearSlot(ItemSlot.BOOTS, "boots") { it.bootsSlot },
		GearSlot(ItemSlot.RING1, "ring") { it.ring1Slot },
		GearSlot(ItemSlot.RING2, "ring") { it.ring2Slot },
		GearSlot(ItemSlot.AMULET, "amulet") { it.amuletSlot },
	)

	/** Dress [character] in the bank's best wisdom gear; a no-op when nothing beats what is worn. */
	suspend fun equipWisdomGear(character: Character): Character =
		equipChoice(character, bestGear(character, ::wisdomScore))

	/**
	 * Dress the fighter against [monsterCode]: the wisdom set when the
	 * simulator says it still wins fast enough — ≥[WIN_RATE_FLOOR] and mean
	 * turns to win no worse than the combat set — else the combat set.
	 */
	suspend fun equipFightGear(character: Character, monsterCode: String): Character {
		val wisdomSet = bestGear(character, ::wisdomScore)
		val combatSet = bestGear(character, ::combatScore)
		if (wisdomSet.isEmpty() && combatSet.isEmpty()) return character

		val chosen = when {
			sameCodes(wisdomSet, combatSet) -> wisdomSet
			else -> {
				val data = simulator.fetchBattleData(character.name, monsterCode)
				val catalog = catalogFor(data.character, wisdomSet.values + combatSet.values)
				val worn = wornCodes(data.character).map { catalog.getValue(it) }
				val wisdom = BattleEngine.runSimulation(
					character = adjusted(
						data.character,
						removed = worn,
						added = wisdomSet.values.distinct().map { catalog.getValue(it) },
					),
					monster = data.monster,
					potions = data.potions,
					iterations = SIM_BATTLES,
				)
				val combat = BattleEngine.runSimulation(
					character = adjusted(
						data.character,
						removed = worn,
						added = combatSet.values.distinct().map { catalog.getValue(it) },
					),
					monster = data.monster,
					potions = data.potions,
					iterations = SIM_BATTLES,
				)
				log.info(
					"Fight gear for {}: wisdom {}% / {} turns-to-win vs combat {}% / {} — {}.",
					character.name, wisdom.winRate, wisdom.turnsToWinMean, combat.winRate, combat.turnsToWinMean,
					if (wisdomAcceptable(wisdom, combat)) "wisdom it is" else "combat it is",
				)
				if (wisdomAcceptable(wisdom, combat)) wisdomSet else combatSet
			}
		}
		return equipChoice(character, chosen)
	}

	/** The fighter's rule: wisdom only when the win rate holds AND the kills are not slower. */
	private fun wisdomAcceptable(wisdom: SimulationReport, combat: SimulationReport): Boolean =
		wisdom.winRate >= WIN_RATE_FLOOR && wisdom.turnsToWinMean <= combat.turnsToWinMean

	/**
	 * The bank's best item per slot by [score], strictly better than what
	 * is worn (ties keep the worn gear — no churn), equippable (item level
	 * ≤ character level), within stock: a code already taken by an earlier
	 * slot counts against the bank stock, so the second ring slot falls
	 * back to the next-best ring or keeps what is worn.
	 */
	private suspend fun bestGear(character: Character, score: (Item) -> Int): Map<ItemSlot, String> {
		val stock = bank.contents()
		val bankItems = stock.keys.associateWith { equipment.item(it) }
		val wornItems = wornCodes(character).associateWith { equipment.item(it) }
		val used = mutableMapOf<String, Int>()

		val choice = linkedMapOf<ItemSlot, String>()
		for (slot in slots) {
			val wornCode = slot.worn(character)
			val wornScore = wornCode.takeIf { it.isNotBlank() }?.let { wornItems.getValue(it) }?.let(score) ?: 0
			val best = bankItems.values
				.filter { it.type == slot.type && it.level <= character.level }
				.filter { stock.getValue(it.code) - (used[it.code] ?: 0) > 0 }
				.maxByOrNull { score(it) }
				?: continue
			if (score(best) > wornScore) {
				used.merge(best.code, 1, Int::plus)
				choice[slot.slot] = best.code
			}
		}
		return choice
	}

	/** Walk the chosen gear through one bank trip: withdraw, one equip call, bank the replaced pieces. */
	private suspend fun equipChoice(character: Character, choice: Map<ItemSlot, String>): Character {
		if (choice.isEmpty()) return character
		log.info(
			"{} equips {} for the task at hand.",
			character.name,
			choice.entries.joinToString { "${it.key.wireName} = ${it.value}" },
		)
		var current = movement.moveToNearest(character, MapContentType.BANK)
		current = bank.withdraw(
			current,
			choice.values.groupingBy { it }.eachCount().map { (code, quantity) -> SimpleItem(code, quantity) },
		)
		current = equipment.equip(current, choice.map { (slot, code) -> EquipRequest(code, slot) })
		return bank.depositAll(current)
	}

	/** The codes worn on our gear slots, blanks and duplicates skipped. */
	private fun wornCodes(character: Character): List<String> =
		slots.map { it.worn(character) }.filter { it.isNotBlank() }.distinct()

	/** The catalog items for [character]'s worn gear plus the extra [codes]. */
	private suspend fun catalogFor(character: Character, codes: Collection<String>): Map<String, Item> =
		(wornCodes(character) + codes).filter { it.isNotBlank() }.distinct()
			.associateWith { equipment.item(it) }

	/**
	 * The character's stats with [removed] gear effects taken off and
	 * [added] applied — how the game aggregates equipping. Stat effects
	 * (attacks, damage bonuses, resistances, HP pool, haste, crit, wisdom)
	 * are modeled; unknown effect codes are ignored.
	 */
	private fun adjusted(base: Character, removed: List<Item>, added: List<Item>): Character {
		val deltas = mutableMapOf<String, Int>()
		removed.forEach { it.effects.forEach { deltas.merge(it.code, -it.value, Int::plus) } }
		added.forEach { it.effects.forEach { deltas.merge(it.code, it.value, Int::plus) } }

		fun delta(code: String): Int = deltas[code] ?: 0
		return base.copy(
			attackFire = base.attackFire + delta("attack_fire"),
			attackEarth = base.attackEarth + delta("attack_earth"),
			attackWater = base.attackWater + delta("attack_water"),
			attackAir = base.attackAir + delta("attack_air"),
			dmg = base.dmg + delta("dmg"),
			dmgFire = base.dmgFire + delta("dmg_fire"),
			dmgEarth = base.dmgEarth + delta("dmg_earth"),
			dmgWater = base.dmgWater + delta("dmg_water"),
			dmgAir = base.dmgAir + delta("dmg_air"),
			resFire = base.resFire + delta("res_fire"),
			resEarth = base.resEarth + delta("res_earth"),
			resWater = base.resWater + delta("res_water"),
			resAir = base.resAir + delta("res_air"),
			maxHp = base.maxHp + delta("hp"),
			haste = base.haste + delta("haste"),
			criticalStrike = base.criticalStrike + delta("critical_strike"),
			wisdom = base.wisdom + delta("wisdom"),
		)
	}

	/** An item's total wisdom. */
	private fun wisdomScore(item: Item): Int =
		item.effects.filter { it.code == "wisdom" }.sumOf { it.value }

	/** A rough total of the item's combat stats. */
	private fun combatScore(item: Item): Int =
		item.effects.filter { it.code in COMBAT_EFFECTS }.sumOf { it.value }

	private fun sameCodes(a: Map<ItemSlot, String>, b: Map<ItemSlot, String>): Boolean = a == b

	companion object {
		/** Wisdom gear must still fight at the task gate's floor — below it the task gets redrawn anyway. */
		private const val WIN_RATE_FLOOR = 90.0

		/** Battles per gear decision — cheap, local, and only needs to rank two candidate sets. */
		private const val SIM_BATTLES = 30

		/** The stat effect codes combat gear is scored on. */
		private val COMBAT_EFFECTS = setOf(
			"attack_fire", "attack_earth", "attack_water", "attack_air",
			"dmg", "dmg_fire", "dmg_earth", "dmg_water", "dmg_air",
			"res_fire", "res_earth", "res_water", "res_air",
			"hp", "haste", "critical_strike",
		)
	}
}
