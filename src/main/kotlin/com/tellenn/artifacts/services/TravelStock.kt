package com.tellenn.artifacts.services

/**
 * The travel-stock policy shared by the bank and the character loops:
 * teleport potions are travel stock, never banked, and topped back up from
 * the account bank on every visit, so movement (#14) always has a potion to
 * weigh against walking.
 */
object TravelStock {

	/** Teleport potions of each kind a character keeps for travel. */
	const val PER_KIND = 2
}
