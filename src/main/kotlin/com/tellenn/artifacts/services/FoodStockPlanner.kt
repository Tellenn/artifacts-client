package com.tellenn.artifacts.services

/**
 * The food-stock policy (roadmap #21): what the bank keeps and when to cook
 * more.
 *
 * Every cookable food is stocked to [TARGET], the same shape as the potion
 * policy: a food whose stock falls **strictly below half** its target triggers
 * a cook, and a started refill runs back to the target (the hysteresis). One
 * food per pass, most useful first: a recipe whose materials the bank already
 * holds goes before one that would need fishing or gathering, then the highest
 * heal, then the most depleted.
 *
 * Pure planning: it never reads the bank or cooks anything.
 */
object FoodStockPlanner {

	/** Bank reserve kept of every cookable food. */
	const val TARGET = 100

	/** One food to restock: its [food] entry and the bank [stock] read. */
	data class Need(val food: Food, val stock: Int) {
		val code: String get() = food.item.code
		val heal: Int get() = food.heal
		val missing: Int get() = (TARGET - stock).coerceAtLeast(0)
	}

	/**
	 * The next food to cook, or null when there is nothing to do.
	 *
	 * A food is eligible when it is under its target *and* either under half
	 * (the trigger) or already [restocking] from an earlier pass. [canCook]
	 * answers whether the character's cooking level and the recipe allow it;
	 * [hasMaterials] says whether the bank holds its ingredients right now
	 * (a preference, never a filter: a missing material is the material
	 * ladder's to acquire).
	 */
	fun next(
		stock: Map<String, Int>,
		foods: Map<String, Food>,
		canCook: (String) -> Boolean,
		hasMaterials: (String) -> Boolean = { true },
		restocking: Set<String> = emptySet(),
	): Need? = foods.values
		.filter { canCook(it.item.code) }
		.map { Need(it, stock[it.item.code] ?: 0) }
		.filter { it.stock < TARGET && (it.code in restocking || it.stock * 2 < TARGET) }
		.minWithOrNull(
			compareBy<Need> { it.code !in restocking }
				.thenBy { !hasMaterials(it.code) }
				.thenByDescending { it.heal }
				.thenBy { it.stock.toDouble() / TARGET }
				.thenBy { it.code },
		)
}
