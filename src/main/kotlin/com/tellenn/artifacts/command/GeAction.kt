package com.tellenn.artifacts.command

/** The five Grand Exchange actions, named like the game's endpoints. */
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
