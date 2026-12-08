package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.action.UnequipRequest
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.ItemSlot
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.MovementService
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.springframework.stereotype.Service

/**
 * The start-of-job routine, shared by every job: before a character starts its
 * role's activity, it goes to the bank and empties itself there — inventory and
 * gold — so every loop begins from a clean, known state.
 *
 * Per character, this runs:
 *  1. fetch the character data (position, inventory, gold);
 *  2. move to the nearest bank tile via [MovementService] (skipped when
 *     already parked on it);
 *  3. deposit the whole inventory, then all the gold via [BankService]
 *     (each skipped when empty) — this also frees the slots the next step needs;
 *  4. strip the starter stick: a freshly created character holds a
 *     `wooden_stick` in the weapon slot, a creation-only item (not tradeable,
 *     not recyclable) that is useless to every role but the fighter. For the
 *     others it is unequipped into the now-free inventory and deposited again.
 *     Skipped when the stick is not worn.
 *
 * The returned [Character] is the updated, post-initialization state straight
 * from the action responses.
 */
@Service
class JobInitializer(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val equipment: EquipmentService,
) {

	/** Runs [initialize] for every roster character, in parallel. Returns the updated character per name. */
	suspend fun initializeAll(): Map<String, Character> = coroutineScope {
		CharacterRoster.all.map { definition ->
			async { definition.name to initialize(definition.name) }
		}.awaitAll().toMap()
	}

	/** The start-of-job routine for one character; returns its refreshed data. */
	suspend fun initialize(character: String): Character {
		var current = gameApi.docs.characters.get(character)
		current = movement.moveToNearest(current, MapContentType.BANK)
		// Bank first: a full inventory rejects the unequip (497), which used to
		// fail the whole boot pass. The first deposit frees the stick's slot.
		current = bank.depositAll(current)
		current = unequipStarterStick(current)
		return bank.depositAll(current)
	}

	/**
	 * New characters are handed [STARTER_STICK] in the weapon slot. It only
	 * exists at creation, and it is useless, so every role but the fighter
	 * takes it off here: it lands in the inventory and the bank deposit that
	 * follows stores it for good. The fighter keeps it while it is its only
	 * weapon; any other worn item is left alone.
	 */
	private suspend fun unequipStarterStick(character: Character): Character {
		if (character.weaponSlot != STARTER_STICK) return character
		if (CharacterRoster.byName(character.name)?.role == CharacterRole.FIGHTER) return character
		return equipment.unequip(character, listOf(UnequipRequest(ItemSlot.WEAPON)))
	}

	companion object {
		/** The creation-only weapon every new character starts with. */
		const val STARTER_STICK = "wooden_stick"
	}
}
