package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.model.character.Character
import org.springframework.stereotype.Service

/**
 * The bank round trip every errand shares (audit Phase 3): the invariant
 * legs of "get to a bank, do the thing, end banked".
 *
 * The bank walk is [MovementService.moveToNearestAvailableBank] — a
 * conditional bank is skipped for the next one, never failed into. The
 * plain nearest-bank walk (`moveToNearest(…, BANK)`) that some errands
 * had drifted onto — walking straight into a 496 when their nearest bank
 * turned out to be conditional — is retired with this class: an errand
 * that is already parked on a bank tile skips the walk entirely.
 *
 * [banked] is the state an errand starts its middle from (a clean slate it
 * withdraws exactly what it needs from) and always ends on (the craft's
 * products, the purchase, the loot). The middle — the withdrawal, the
 * walk to the workshop, merchant or exchange, the action, the recovery —
 * stays the caller's, with its own logging and failure policy.
 *
 * [MovementService] and [BankService] never depend on each other
 * (deliberately — the audit's no-cycle property); this class is the one
 * place allowed to compose them.
 */
@Service
class BankErrand(
	private val movement: MovementService,
	private val bank: BankService,
) {

	/**
	 * The banked state: everything deposited at the nearest accessible
	 * bank. As an errand's entry it empties the bag before a precise
	 * withdrawal; as its return leg it stores whatever the middle
	 * produced or collected. A character already parked on an accessible
	 * bank costs no walk.
	 */
	suspend fun banked(character: Character): Character =
		bank.depositAll(movement.moveToNearestAvailableBank(character))
}
