package com.tellenn.artifacts.command

/**
 * A manual Grand Exchange task (roadmap #10): the five GE actions mirrored
 * 1:1, so the front-end does the market browsing and the backend only
 * executes. Which fields an action needs:
 *
 * - [GeAction.BUY] / [GeAction.FILL] — [orderId] + [quantity];
 * - [GeAction.CANCEL] — [orderId];
 * - [GeAction.CREATE_BUY] / [GeAction.CREATE_SELL] — [code] + [quantity] + [price].
 */
data class GeCommand(
	val action: GeAction,
	val orderId: String? = null,
	val code: String? = null,
	val quantity: Int? = null,
	val price: Int? = null,
) {

	/** This command with every field its action needs present, or an error naming the first missing/invalid one. */
	fun validated(): GeCommand {
		fun text(value: String?, field: String): String = requireNotNull(value) { "${action.label()} needs $field" }
		fun positive(value: Int?, field: String): Int {
			val number = requireNotNull(value) { "${action.label()} needs $field" }
			require(number > 0) { "$field must be positive (was $number)" }
			return number
		}
		when (action) {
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
		return this
	}
}

/** The five GE actions, named like the game's endpoints. */
enum class GeAction {
	/** Take an existing sell order. */
	BUY,

	/** Sell to an existing buy order. */
	FILL,

	/** Place a buy order. */
	CREATE_BUY,

	/** Place a sell order. */
	CREATE_SELL,

	/** Cancel a buy or sell order. */
	CANCEL,
	;

	/** Lower-case name for messages, e.g. "create_buy". */
	fun label(): String = name.lowercase()
}
