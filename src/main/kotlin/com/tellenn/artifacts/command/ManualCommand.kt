package com.tellenn.artifacts.command

/**
 * A manual order (roadmap #12): the front-end's way to steer a character away
 * from its automated job. One shape reused by every order route, each order
 * reading only the fields it needs:
 *
 * - [ManualOrder.GATHER] — [code] (the item to gather), optional [quantity]
 *   (default: one full bag);
 * - [ManualOrder.FIGHT] — [monster] (the target; a boss becomes a group-up);
 * - [ManualOrder.GROUP_UP] — [monster] (the boss to assemble the crew on);
 * - [ManualOrder.GRIND] — [monster], [code] (the drop to count) and [quantity];
 * - [ManualOrder.CRAFT] — [code] (the item to craft) and optional [quantity]
 *   (default 1: missing materials are delegated to the shared pool);
 * - [ManualOrder.MERCHANT_SELL] / [ManualOrder.MERCHANT_BUY] — [npc], [code]
 *   and [quantity];
 * - [ManualOrder.BANK_USE] / [ManualOrder.BANK_DESTROY] — [code] and
 *   [quantity] (the units withdrawn from the shared bank, then used or
 *   destroyed by the runner);
 * - [ManualOrder.GRAND_EXCHANGE] — [action] plus [orderId]/[quantity] for
 *   order actions, [code]/[quantity]/[price] for placements (see [GeAction]).
 *
 * Every order may name a [character] to override the backend's role routing
 * (see `pilot/ManualTaskService`); omitted, the crew member owning the
 * activity runs it.
 */
data class ManualCommand(
	val code: String? = null,
	val monster: String? = null,
	val npc: String? = null,
	val quantity: Int? = null,
	val character: String? = null,
	val action: GeAction? = null,
	val orderId: String? = null,
	val price: Int? = null,
) {

	/** This command with every field its [order] needs present, or an error naming the first missing/invalid one. */
	fun validated(order: ManualOrder): ManualCommand {
		fun text(value: String?, field: String): String = requireNotNull(value) { "${order.label()} needs $field" }
		fun positive(value: Int?, field: String): Int {
			val number = requireNotNull(value) { "${order.label()} needs $field" }
			require(number > 0) { "$field must be positive (was $number)" }
			return number
		}
		character?.let { require(it.isNotBlank()) { "character must not be blank" } }
		when (order) {
			ManualOrder.GATHER -> {
				text(code, "code")
				quantity?.let { require(it > 0) { "quantity must be positive (was $it)" } }
			}

			ManualOrder.FIGHT -> text(monster, "monster")

			ManualOrder.GROUP_UP -> text(monster, "monster")

			ManualOrder.GRIND -> {
				text(monster, "monster")
				text(code, "code")
				positive(quantity, "quantity")
			}

			ManualOrder.CRAFT -> {
				text(code, "code")
				quantity?.let { require(it > 0) { "quantity must be positive (was $it)" } }
			}

			ManualOrder.MERCHANT_SELL, ManualOrder.MERCHANT_BUY -> {
				text(npc, "npc")
				text(code, "code")
				positive(quantity, "quantity")
			}

			ManualOrder.BANK_USE, ManualOrder.BANK_DESTROY -> {
				text(code, "code")
				positive(quantity, "quantity")
			}

			ManualOrder.GRAND_EXCHANGE -> when (val geAction = requireNotNull(action) { "grand_exchange needs action" }) {
				GeAction.BUY, GeAction.FILL -> {
					text(orderId, "orderId")
					positive(quantity, "quantity")
				}

				GeAction.CANCEL -> text(orderId, "orderId")

				GeAction.CREATE_BUY, GeAction.CREATE_SELL -> {
					text(code, "code")
					positive(quantity, "quantity")
					positive(price, "price")
				}
			}
		}
		return this
	}

	/**
	 * A short one-line summary of the order's target for the objective label
	 * (roadmap #23): the action, item / monster / NPC, order id and quantity,
	 * whichever the order uses.
	 */
	fun objectiveDetail(): String = listOfNotNull(
		action?.name?.lowercase(),
		code,
		monster,
		npc,
		orderId?.let { "#$it" },
		quantity?.let { "×$it" },
		price?.let { "@$it" },
	).joinToString(" ")
}

/** The manual order kinds (roadmap #12) — one per manual errand the crew can be sent on. */
enum class ManualOrder {
	/** Gather an item at its resource until a quantity (or one full bag). */
	GATHER,

	/** Fight one specific monster; a boss becomes a group-up call. */
	FIGHT,

	/** Assemble the crew on one boss (an explicit group-up, no fight order). */
	GROUP_UP,

	/** Fight one specific monster until a quantity of a named drop is banked. */
	GRIND,

	/** Craft a quantity of one item, delegating any missing materials to the shared pool. */
	CRAFT,

	/** Sell a quantity of an item to a specific NPC merchant. */
	MERCHANT_SELL,

	/** Buy a quantity of an item from a specific NPC merchant. */
	MERCHANT_BUY,

	/** One Grand Exchange action (buy, fill, place or cancel an order). */
	GRAND_EXCHANGE,

	/** Use a quantity of a bank item on the runner. */
	BANK_USE,

	/** Destroy a quantity of a bank item. */
	BANK_DESTROY,
	;

	/** Lower-case name for messages, e.g. "merchant_sell". */
	fun label(): String = name.lowercase()
}
