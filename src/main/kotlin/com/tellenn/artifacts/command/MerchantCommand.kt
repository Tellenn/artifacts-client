package com.tellenn.artifacts.command

/**
 * A manual NPC merchant purchase (roadmap #11): the front-end browsed the
 * listings (`GET /report/merchant-items`) and asks the backend to buy
 * [quantity] of [code] at the merchant [npc]. The listing's currency and
 * price are re-resolved at execution, never trusted from the caller.
 */
data class MerchantCommand(
	val npc: String,
	val code: String,
	val quantity: Int,
) {

	/** This command with every field present and valid, or an error naming the first invalid one. */
	fun validated(): MerchantCommand {
		require(npc.isNotBlank()) { "the merchant (npc) is required" }
		require(code.isNotBlank()) { "the item code is required" }
		require(quantity > 0) { "quantity must be positive (was $quantity)" }
		return this
	}
}
