package com.tellenn.artifacts.services

/**
 * The alchemist's potion-stock policy (roadmap #21): what the bank keeps and
 * when to brew more.
 *
 * Every potion kind has a target: [HEALING_TARGET] for healing potions
 * (`restore`/`splash_restore`), [TELEPORT_TARGET] for teleport potions, and
 * [DEFAULT_TARGET] for every other potion. A kind is restocked once its stock
 * falls **strictly below half** its target, and the restock aims back at the
 * target. Pure planning: it never reads the bank or crafts anything.
 */
object PotionStockPlanner {

	/** Bank reserve kept of each healing potion. */
	const val HEALING_TARGET = 400

	/** Bank reserve kept of each teleport potion. */
	const val TELEPORT_TARGET = 200

	/** Bank reserve kept of every other potion. */
	const val DEFAULT_TARGET = 100

	/** The bank stock a [kind] is kept at. */
	fun target(kind: PotionKind): Int = when (kind) {
		PotionKind.HEALING -> HEALING_TARGET
		PotionKind.TELEPORT -> TELEPORT_TARGET
		PotionKind.OTHER -> DEFAULT_TARGET
	}

	/** Stock strictly under this level triggers a restock: half the target. */
	fun restockBelow(kind: PotionKind): Int = target(kind) / 2

	/** One potion to restock: its [potion], the bank [stock] read, and what is missing to the target. */
	data class Need(val potion: Potion, val stock: Int) {
		val code: String get() = potion.item.code
		val kind: PotionKind get() = potion.kind
		val target: Int get() = PotionStockPlanner.target(kind)
		val missing: Int get() = (target - stock).coerceAtLeast(0)
	}

	/**
	 * The next potion to restock, or null when there is nothing to do.
	 *
	 * A kind is eligible when it is under its target *and* either under half
	 * (the trigger) or already [restocking] from an earlier pass (the
	 * hysteresis: once started, the refill runs to the target instead of
	 * stopping at the first batch above half) *and* the crew can supply its
	 * materials ([canAcquire] — a restock nobody can serve is not planned,
	 * it would only queue work that idles the crew). A started refill goes
	 * first; among eligible kinds the lowest stock relative to the target
	 * wins (ties by code).
	 *
	 * [canAcquire] is asked only of kinds already under their trigger, so a
	 * caller that resolves it expensively (catalog reads) never pays for a
	 * kind at its target.
	 */
	fun next(
		stock: Map<String, Int>,
		potions: Map<String, Potion>,
		canCraft: (String) -> Boolean,
		restocking: Set<String> = emptySet(),
		canAcquire: (Need) -> Boolean = { true },
	): Need? = potions.values
		.filter { canCraft(it.item.code) }
		.map { Need(it, stock[it.item.code] ?: 0) }
		.filter { it.stock < it.target && (it.code in restocking || it.stock * 2 < it.target) }
		.filter(canAcquire)
		.minWithOrNull(
			compareBy<Need> { it.code !in restocking }
				.thenBy { it.stock.toDouble() / it.target }
				.thenBy { it.code },
		)
}
