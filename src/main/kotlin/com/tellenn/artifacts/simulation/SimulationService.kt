package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.catalog.CatalogCache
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
	private val catalogs: CatalogCache,
) {

	/** Validate [request], fetch its inputs and simulate it. */
	suspend fun simulate(request: SimulationRequest): SimulationView {
		request.validated()
		return coroutineScope {
			val character = async { gameApi.docs.characters.get(request.characterName) }
			val monster = async { gameApi.docs.monsters.get(request.monsterCode) }
			val live = character.await()
			val fighter = withGear(live, request.gearOverlay)
			val potions = potionLoadout(request.potions, fighter)
			val report = BattleEngine.runSimulation(
				character = fighter,
				monster = monster.await(),
				potions = potions,
				iterations = request.runCount,
				seed = request.seed,
			)
			SimulationView.from(
				report,
				includeLogs = request.keepLogs,
				loadout = loadoutOf(live, request.gearOverlay, potions),
			)
		}
	}

	/**
	 * What the engine actually fought with, slot by slot: the request's overlay
	 * where it named a slot, the live snapshot everywhere else (empty slots
	 * included), plus the potion stacks. Names come from the cached catalog, so
	 * this costs no game read.
	 */
	private suspend fun loadoutOf(
		base: Character,
		overlay: Map<String, String>,
		potions: List<EquippedPotion>,
	): SimulationLoadoutView {
		// A catalog read failure degrades to the raw codes: the battle itself
		// does not need the names, so it must never fail on them.
		val names = runCatching { catalogs.items() }.getOrDefault(emptyList()).associate { it.code to it.name }
		return SimulationLoadoutView(
			slots = GearLoadout.SLOTS.keys.map { slot ->
				val overridden = overlay[slot]?.takeIf { it.isNotBlank() }
				val code = overridden ?: GearLoadout.wornCode(base, slot).takeIf { it.isNotBlank() }
				LoadoutSlotView(
					slot = slot,
					code = code,
					name = code?.let { names[it] ?: it },
					source = if (overridden != null) LoadoutSource.OVERLAY else LoadoutSource.WORN,
				)
			},
			potions = potions.map { PotionStackView(it.code, it.name, it.quantity) },
		)
	}

	/**
	 * [base] with the [gear] overlay applied: each named slot drops what it
	 * wears (effects removed) and gains the requested item (effects added).
	 * Slots left out keep the live loadout. Utility slots are [potionLoadout]'s.
	 */
	private suspend fun withGear(base: Character, gear: Map<String, String>): Character {
		if (gear.isEmpty()) return base
		val removed = gear.keys.map { slot -> GearLoadout.wornCode(base, slot) }.filter { it.isNotBlank() }
		val added = gear.values.filter { it.isNotBlank() }
		val catalog = catalogOf((removed + added).distinct())
		return GearLoadout.apply(base, gear, catalog)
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

}
