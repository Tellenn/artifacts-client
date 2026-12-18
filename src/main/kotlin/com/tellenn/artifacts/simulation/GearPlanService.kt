package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.GearScoring
import org.springframework.stereotype.Service

/**
 * The read-only gear plan (roadmap #25): for one character and one monster,
 * what the bank offers in each equipment slot, how it scores against that
 * monster, and the best strictly-better pick per slot.
 *
 * It is the front-end's what-if source: the same slot table as the simulation
 * ([GearLoadout]) and the crew's real score ([GearScoring.combatAgainst]),
 * never an equip. Bank stock is consumed greedily across slots, so two rings
 * never claim the same unit, and a unique item (artifact) is planned at most
 * once per character however many the bank holds. A failed bank read degrades
 * to worn items only.
 */
@Service
class GearPlanService(
	private val gameApi: GameApi,
	private val catalogs: CatalogCache,
	private val bank: BankService,
) {

	/** Rank [characterName]'s bank gear against [monsterCode]. */
	suspend fun plan(characterName: String, monsterCode: String): GearPlanView {
		val character = gameApi.docs.characters.get(characterName)
		val monster = gameApi.docs.monsters.get(monsterCode)
		val catalog = catalogs.items().associateBy { it.code }
		val stock = runCatching { bank.contents() }.getOrNull()
		val used = mutableMapOf<String, Int>()
		// A unique item (artifact) is one per character: worn ones are already spent.
		val taken = GearLoadout.SLOTS.filterValues { GearLoadout.isUnique(it) }.keys
			.map { GearLoadout.wornCode(character, it) }
			.filter { it.isNotBlank() }
			.toMutableSet()

		val slots = GearLoadout.SLOTS.map { (slot, type) ->
			val wornCode = GearLoadout.wornCode(character, slot).takeIf { it.isNotBlank() }
			val wornItem = wornCode?.let(catalog::get)
			val worn = wornItem?.let {
				GearOptionView(it.code, it.name, it.level, GearScoring.combatAgainst(it, monster), stock = 0)
			}
			val wornScore = worn?.score ?: 0
			val options = if (stock == null) {
				emptyList()
			} else {
				catalog.values
					.filter { it.type == type && it.level <= character.level }
					.filter { (stock[it.code] ?: 0) > 0 }
					.map {
						GearOptionView(
							code = it.code,
							name = it.name,
							level = it.level,
							score = GearScoring.combatAgainst(it, monster),
							stock = stock[it.code] ?: 0,
						)
					}
					.sortedWith(compareByDescending<GearOptionView> { it.score }.thenBy { it.code })
			}
			val best = options
				.filter { (stock?.get(it.code) ?: 0) - (used[it.code] ?: 0) > 0 }
				.firstOrNull { !GearLoadout.isUnique(type) || it.code !in taken }
				?.takeIf { it.score > wornScore }
			if (best != null) {
				used.merge(best.code, 1, Int::plus)
				if (GearLoadout.isUnique(type)) taken += best.code
			}
			GearSlotPlanView(slot = slot, type = type, worn = worn, options = options, best = best?.code)
		}
		return GearPlanView(
			character = character.name,
			monster = monster.code,
			monsterName = monster.name,
			bankKnown = stock != null,
			slots = slots,
		)
	}
}
