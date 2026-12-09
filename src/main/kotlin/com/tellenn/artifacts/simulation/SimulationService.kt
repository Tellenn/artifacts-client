package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.springframework.stereotype.Service

/**
 * The simulation endpoint's logic (roadmap #19): fetch the live character
 * snapshot and the monster catalog entry, apply the request's loadout
 * overlay, run the local Monte-Carlo engine and flatten the report for the
 * front-end.
 *
 * Only free game reads happen here (character, monster, items) — no game
 * action, no cooldown, and the batch itself is CPU-only, so the front can
 * launch as many runs as it likes.
 */
@Service
class SimulationService(
	private val gameApi: GameApi,
) {

	/** Validate [request], fetch its inputs and simulate it. */
	suspend fun simulate(request: SimulationRequest): SimulationView {
		request.validated()
		return coroutineScope {
			val character = async { gameApi.docs.characters.get(request.characterName) }
			val monster = async { gameApi.docs.monsters.get(request.monsterCode) }
			val fighter = withGear(character.await(), request.gearOverlay)
			val potions = potionLoadout(request.potions, fighter)
			val report = BattleEngine.runSimulation(
				character = fighter,
				monster = monster.await(),
				potions = potions,
				iterations = request.runCount,
				seed = request.seed,
			)
			SimulationView.from(report, includeLogs = request.keepLogs)
		}
	}

	/**
	 * [base] with the [gear] overlay applied: each named slot drops what it
	 * wears (effects removed) and gains the requested item (effects added).
	 * Slots left out keep the live loadout. Utility slots are [potionLoadout]'s.
	 */
	private suspend fun withGear(base: Character, gear: Map<String, String>): Character {
		if (gear.isEmpty()) return base
		val removed = gear.keys.map { slot -> wornCode(base, slot) }.filter { it.isNotBlank() }
		val added = gear.values.filter { it.isNotBlank() }
		val catalog = catalogOf((removed + added).distinct())
		gear.forEach { (slot, code) ->
			val expected = SimulationRequest.GEAR_SLOTS.getValue(slot)
			require(catalog.getValue(code).type == expected) {
				"item '$code' is a ${catalog.getValue(code).type}, not a $expected ('$slot' slot)"
			}
		}
		return GearEffects.withGear(
			base = base,
			removed = removed.map(catalog::getValue),
			added = added.map(catalog::getValue),
		)
	}

	/**
	 * The potion stacks to fight with: the request's utility loadout when it
	 * sends one, else whatever [character] has equipped. Each stack starts
	 * every simulated battle full, as in [BattleEngine].
	 */
	private suspend fun potionLoadout(overrides: Map<String, Int>?, character: Character): List<EquippedPotion> =
		if (overrides != null) {
			coroutineScope {
				overrides.map { (code, quantity) ->
					async { EquippedPotion.fromItem(gameApi.docs.items.get(code), quantity) }
				}.awaitAll()
			}
		} else {
			character.utilityStacks().map { (code, quantity) ->
				EquippedPotion.fromItem(gameApi.docs.items.get(code), quantity)
			}
		}

	/** The item catalog entries for [codes], fetched concurrently. */
	private suspend fun catalogOf(codes: List<String>): Map<String, Item> =
		coroutineScope {
			codes.associateWith { code -> async { gameApi.docs.items.get(code) } }
				.mapValues { (_, item) -> item.await() }
		}

	/** The code worn in one equipment slot of [character]. */
	private fun wornCode(character: Character, slot: String): String = when (slot) {
		"weapon" -> character.weaponSlot
		"rune" -> character.runeSlot
		"shield" -> character.shieldSlot
		"helmet" -> character.helmetSlot
		"body_armor" -> character.bodyArmorSlot
		"leg_armor" -> character.legArmorSlot
		"boots" -> character.bootsSlot
		"ring1" -> character.ring1Slot
		"ring2" -> character.ring2Slot
		"amulet" -> character.amuletSlot
		"artifact1" -> character.artifact1Slot
		"artifact2" -> character.artifact2Slot
		"artifact3" -> character.artifact3Slot
		else -> error("validated request has an unknown gear slot: $slot")
	}
}
