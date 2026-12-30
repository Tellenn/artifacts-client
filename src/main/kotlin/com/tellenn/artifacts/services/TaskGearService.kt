package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.model.action.EquipRequest
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.ItemSlot
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.crew.GroupFightRole
import com.tellenn.artifacts.simulation.BattleEngine
import com.tellenn.artifacts.simulation.BattleSimulator
import com.tellenn.artifacts.simulation.GearEffects
import com.tellenn.artifacts.simulation.GearLoadout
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
 * - [equipGroupFightGear] (boss rendezvous and raids): the group-fight
 *   doctrine ([GroupFightRole]) — the **tank** wears resistances, HP and
 *   threat against that monster plus a protection rune, the **strikers**
 *   wear attack kit plus an offensive rune. This is the only pass that
 *   dresses the rune slot.
 *
 * A pass re-checks cheaply (bank read + catalog reads, no actions) and is a
 * full no-op when nothing in the bank beats what is worn.
 *
 * **High-level: it never calls the game action API itself** — only
 * [MovementService], [BankService], [EquipmentService] (equip/unequip and
 * catalog reads), [CombatService] (healing to full before a swap: the game
 * refuses — 483 — to let a character whose HP sits at or below what a worn
 * HP-granting piece grants unequip it) and the simulator stack for the
 * fighter's decision.
 */
@Service
class TaskGearService(
	gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val equipment: EquipmentService,
	/**
	 * Healing before a swap. Defaulted over the shared [gameApi] so manual
	 * constructions stay as they are; Spring injects the real bean.
	 */
	private val combat: CombatService = CombatService(gameApi),
	/** The local fight oracle. Defaulted over the shared [gameApi] so manual constructions stay as they are; Spring injects the real bean. */
	private val simulator: BattleSimulator = BattleSimulator(gameApi),
) {

	private val log = LoggerFactory.getLogger(TaskGearService::class.java)
	private val monsters = gameApi.docs.monsters

	/** One equipment slot: its equip name, the item type that fills it, and the worn item's code. */
	private data class GearSlot(
		val slot: ItemSlot,
		val type: String,
		val worn: (Character) -> String,
	) {
		/** Artifacts are unique per character: three slots, each a different artifact. */
		val unique: Boolean get() = GearLoadout.isUnique(type)
	}

	/**
	 * The gear slots we dress, from the shared loadout seam. The rune is a
	 * combat ability, not a gear choice for the wisdom/combat/fight passes;
	 * the group-fight doctrine ([equipGroupFightGear]) is the one pass that
	 * dresses it. Utilities and bags are not gear choices either.
	 */
	private fun gearSlots(withRune: Boolean = false): List<GearSlot> = GearLoadout.SLOTS
		.filterKeys { withRune || it != "rune" }
		.map { (wire, type) ->
			GearSlot(ItemSlot.valueOf(wire.uppercase()), type) { character -> GearLoadout.wornCode(character, wire) }
		}

	/** The slots the solo passes dress (every loadout slot except the rune). */
	private val slots: List<GearSlot> = gearSlots()

	/** The slots a group fight dresses — the rune included. */
	private val groupSlots: List<GearSlot> = gearSlots(withRune = true)

	/** Dress [character] in the bank's best wisdom gear; a no-op when nothing beats what is worn. */
	suspend fun equipWisdomGear(character: Character): Character =
		equipChoice(character) { candidate -> bestGear(candidate, slots, GearScoring::wisdom) }

	/**
	 * Dress [character] in the bank's best **combat** gear, no simulation:
	 * for fights where survival is the point (raids) wisdom must never win on
	 * a marginal win-rate tie. A no-op when nothing beats what is worn.
	 */
	suspend fun equipCombatGear(character: Character): Character =
		equipChoice(character) { candidate -> bestGear(candidate, slots, GearScoring::combat) }

	/**
	 * Dress [character] for a **group fight** against [monsterCode] in
	 * [role] — the crew's doctrine (see [GroupFightRole]): the tank wears
	 * the bank's best defensive kit against that monster — resistances
	 * scaled by the monster's attack ([GearScoring.tankAgainst]), HP,
	 * threat — plus the best protection rune, while its weapon stays scored
	 * for attack ([GearScoring.combatAgainst]): a tank that never swings
	 * contributes nothing to the ≥90% win gate the fight is gated on. A
	 * striker wears the best attack kit against that monster plus the best
	 * offensive rune. The rune slot is dressed here and only here: a rune
	 * is a combat ability whose keywords matter in group fights, and no
	 * solo pass ever takes it off — the rune stays on between fights
	 * instead of churning the bank.
	 */
	suspend fun equipGroupFightGear(character: Character, monsterCode: String, role: GroupFightRole): Character {
		val monster = monsters.get(monsterCode)
		return equipChoice(character) { candidate ->
			bestGear(candidate, groupSlots) { item ->
				when {
					item.type == "rune" -> GearScoring.rune(item, role)
					role == GroupFightRole.TANK && item.type != "weapon" -> GearScoring.tankAgainst(item, monster)
					else -> GearScoring.combatAgainst(item, monster)
				}
			}
		}
	}

	/**
	 * Dress the fighter against [monsterCode]: the wisdom set when the
	 * simulator says it still wins fast enough — ≥[WIN_RATE_FLOOR] and mean
	 * turns to win no worse than the combat set — else the combat set. The
	 * combat set is ranked **against that monster** ([GearScoring.combatAgainst]):
	 * a weapon of the element it resists loses to one it is weak to, even
	 * when its raw stats look better.
	 */
	suspend fun equipFightGear(character: Character, monsterCode: String): Character {
		val monster = monsters.get(monsterCode)
		val wisdomSet = bestGear(character, slots, GearScoring::wisdom)
		val combatSet = bestGear(character, slots) { GearScoring.combatAgainst(it, monster) }
		if (wisdomSet.isEmpty() && combatSet.isEmpty()) return character

		val wisdomWins = when {
			sameCodes(wisdomSet, combatSet) -> true
			else -> {
				val data = simulator.fetchBattleData(character.name, monsterCode)
				val catalog = catalogFor(data.character, wisdomSet.values + combatSet.values)
				val worn = wornCodes(data.character).map { catalog.getValue(it) }
				val wisdom = BattleEngine.runSimulation(
					character = GearEffects.withGear(
						data.character,
						removed = worn,
						added = wisdomSet.values.distinct().map { catalog.getValue(it) },
					),
					monster = data.monster,
					potions = data.potions,
					iterations = SIM_BATTLES,
				)
				val combat = BattleEngine.runSimulation(
					character = GearEffects.withGear(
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
				wisdomAcceptable(wisdom, combat)
			}
		}
		// The winning strategy re-runs inside the bank trip: the simulated
		// sets were read before the simulations, and the bank may have moved
		// since (a shared stock) — the freshest best set of the same strategy
		// is what gets worn.
		val score: (Item) -> Int = if (wisdomWins) {
			GearScoring::wisdom
		} else {
			{ item -> GearScoring.combatAgainst(item, monster) }
		}
		return equipChoice(character) { candidate -> bestGear(candidate, slots, score) }
	}

	/** The fighter's rule: wisdom only when the win rate holds AND the kills are not slower. */
	private fun wisdomAcceptable(wisdom: SimulationReport, combat: SimulationReport): Boolean =
		wisdom.winRate >= WIN_RATE_FLOOR && wisdom.turnsToWinMean <= combat.turnsToWinMean

	/**
	 * The bank's best item per slot of [slots] by [score], strictly better
	 * than what is worn (ties keep the worn gear — no churn), equippable
	 * (item level ≤ character level), within stock: a code already taken by
	 * an earlier slot counts against the bank stock, so the second ring slot
	 * falls back to the next-best ring or keeps what is worn. A unique item
	 * (artifact) is claimed at most once per character whatever the stock,
	 * and one already worn counts as taken.
	 */
	private suspend fun bestGear(
		character: Character,
		slots: List<GearSlot>,
		score: (Item) -> Int,
	): Map<ItemSlot, String> {
		val stock = bank.contents()
		val bankItems = stock.keys.associateWith { equipment.item(it) }
		// The worn codes come from the slots being dressed — the group pass
		// includes the rune, and scoring a worn rune it cannot see would
		// both mis-rank it and crash the lookup.
		val wornItems = slots.map { it.worn(character) }.filter { it.isNotBlank() }.distinct()
			.associateWith { equipment.item(it) }
		val used = mutableMapOf<String, Int>()
		// A unique item worn anywhere is taken for the whole pass: the game rejects a second copy.
		val taken = wornItems.values.filter { GearLoadout.isUnique(it.type) }.map { it.code }.toMutableSet()

		val choice = linkedMapOf<ItemSlot, String>()
		for (slot in slots) {
			val wornCode = slot.worn(character)
			val wornScore = wornCode.takeIf { it.isNotBlank() }?.let { wornItems.getValue(it) }?.let(score) ?: 0
			val best = bankItems.values
				.filter { it.type == slot.type && it.level <= character.level }
				.filter { stock.getValue(it.code) - (used[it.code] ?: 0) > 0 }
				.filter { !slot.unique || it.code !in taken }
				.maxWithOrNull(compareBy<Item> { score(it) }.thenByDescending { it.code })
				?: continue
			if (score(best) > wornScore) {
				used.merge(best.code, 1, Int::plus)
				if (slot.unique) taken += best.code
				choice[slot.slot] = best.code
			}
		}
		return choice
	}

	/**
	 * Walk the gear [decide] chooses through one bank trip: heal to full
	 * first when wounded (unequipping HP-granting gear is refused — 483 —
	 * while current HP is at or below what that gear grants), withdraw, one
	 * equip call — a 483 that still slips through, say a snapshot that went
	 * stale mid-trip, gets one recovery and one retry — then bank the
	 * replaced pieces. An empty choice does nothing at all, recovering
	 * included.
	 *
	 * [decide] may be asked twice: a [BankStockShortfall] — the bank is
	 * shared, and another character took the stock between the decision and
	 * the withdrawal (two strikers racing for one attack rune) — re-decides
	 * **once** on the resynced state before giving up, so a single-copy item
	 * never idles a whole pass on a race between participants. The re-decide
	 * sees the trip's latest character snapshot (healed, at the bank).
	 */
	private suspend fun equipChoice(
		character: Character,
		decide: suspend (Character) -> Map<ItemSlot, String>,
	): Character {
		val choice = decide(character)
		if (choice.isEmpty()) return character
		var current = character
		try {
			current = trip(current, choice)
		} catch (shortfall: BankStockShortfall) {
			val retry = decide(current)
			if (retry.isEmpty()) {
				log.warn(
					"{}: the bank ran out of the chosen gear ({}), and nothing else is worth wearing — keeping what is worn.",
					character.name, shortfall.requested.joinToString { it.code },
				)
				return bank.depositAll(current)
			}
			log.info(
				"{}: the bank ran out of the chosen gear ({}), re-deciding on the fresh stock.",
				character.name, shortfall.requested.joinToString { it.code },
			)
			current = trip(current, retry)
		}
		return bank.depositAll(current)
	}

	/** One bank trip for [choice]: the pre-trip heal, then withdraw → equip. */
	private suspend fun trip(character: Character, choice: Map<ItemSlot, String>): Character {
		log.info(
			"{} equips {} for the task at hand.",
			character.name,
			choice.entries.joinToString { "${it.key.wireName} = ${it.value}" },
		)
		// The heal comes before the bank trip: a wounded character may be
		// unable to legally take off what it wears, and failing the equip
		// after the withdrawal strands the trip (the pass would bank the
		// withdrawn piece, withdraw it again, and fail forever).
		var current = if (character.hp < character.maxHp) combat.recover(character) else character
		current = movement.moveToNearest(current, MapContentType.BANK)
		current = bank.withdraw(
			current,
			choice.values.groupingBy { it }.eachCount().map { (code, quantity) -> SimpleItem(code, quantity) },
		)
		val equips = choice.map { (slot, code) -> EquipRequest(code, slot) }
		current = try {
			equipment.equip(current, equips)
		} catch (refused: GameApiException) {
			if (refused.statusCode != NOT_ENOUGH_HP_STATUS) throw refused
			log.warn(
				"{} cannot equip yet ({}): recovering and retrying once.",
				current.name, refused.error?.message ?: refused.message,
			)
			current = combat.recover(current)
			equipment.equip(current, equips)
		}
		return current
	}

	/** The codes worn on our gear slots, blanks and duplicates skipped. */
	private fun wornCodes(character: Character): List<String> =
		slots.map { it.worn(character) }.filter { it.isNotBlank() }.distinct()

	/** The catalog items for [character]'s worn gear plus the extra [codes]. */
	private suspend fun catalogFor(character: Character, codes: Collection<String>): Map<String, Item> =
		(wornCodes(character) + codes).filter { it.isNotBlank() }.distinct()
			.associateWith { equipment.item(it) }

	private fun sameCodes(a: Map<ItemSlot, String>, b: Map<ItemSlot, String>): Boolean = a == b

	companion object {
		/** Wisdom gear must still fight at the task gate's floor — below it the task gets redrawn anyway. */
		private const val WIN_RATE_FLOOR = 90.0

		/** Battles per gear decision — cheap, local, and only needs to rank two candidate sets. */
		private const val SIM_BATTLES = 30
	}
}

/** The game's "not enough HP to unequip" status: taking off HP-granting gear would drop the character to ≤ 0 HP. */
private const val NOT_ENOUGH_HP_STATUS = 483
