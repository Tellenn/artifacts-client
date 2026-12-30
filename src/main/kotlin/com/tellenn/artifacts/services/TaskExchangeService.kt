package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.task.Rewards
import com.tellenn.artifacts.pilot.CharacterRoster
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The task-coin spending doctrine (the owner's call, 2026-12): task coins
 * are **never spent at a merchant** — the tasks trader's listings are
 * invisible to every purchase path ([MerchantService]). They exist for the
 * tasks master's random reward exchange alone, run by **Cloud and only
 * Cloud** right after a task he completed: with [EXCHANGE_COST] coins for
 * the exchange plus [COIN_MARGIN] kept in the bank as a safety cushion for
 * redraws, so the pass only fires from [EXCHANGE_THRESHOLD] banked coins
 * (16+) on.
 *
 * One errand, the character standing banked at a bank (the task cycle's
 * post-completion state): withdraw the coins, walk to the monsters tasks
 * master (the master this crew's cycle always uses), exchange, then spend
 * the drawn reward by its shape —
 *
 *  - **usable as gold** (an item whose effect is `gold`, e.g. the small bag
 *    of gold): used on the spot, the gold lands in the purse;
 *  - **anything else** (rare task materials, gems): banked for the crew —
 *    the rare materials are exactly what the rare gear recipes wait on.
 *
 * The purse and any leftover items are banked on the way out, so the pass
 * still ends emptied at the bank.
 *
 * Low-level: it reads the item catalog (free reads) and calls the task and
 * use actions directly; the movement, bank and task services do the rest.
 */
@Service
class TaskExchangeService(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val bank: BankService,
	private val tasks: TaskService,
) {

	private val log = LoggerFactory.getLogger(TaskExchangeService::class.java)

	/**
	 * Cloud's post-task bonus: the exchange errand when the doctrine's gates
	 * pass (Cloud alone, the bank at [EXCHANGE_THRESHOLD] coins or more),
	 * [character] unchanged otherwise. A concurrent withdrawal that empties
	 * the bank before ours (478, the state already resynced) skips the
	 * exchange for this pass instead of failing it — the completed task is
	 * already banked, the next pass retries.
	 */
	suspend fun exchangeAfterTask(character: Character): Character {
		if (character.name != CharacterRoster.CLOUD.name) return character
		if ((bank.contents()[TaskService.TASKS_COIN] ?: 0) < EXCHANGE_THRESHOLD) return character

		var current = try {
			bank.withdraw(character, listOf(SimpleItem(TaskService.TASKS_COIN, TaskService.EXCHANGE_COST)))
		} catch (shortfall: BankStockShortfall) {
			log.info(
				"{}: the tasks coins left the bank before the exchange ({}) — skipping it this pass.",
				character.name, shortfall.message,
			)
			return character
		}
		current = movement.moveToNearest(
			current,
			MapContentType.TASKS_MASTER,
			contentCode = TaskService.MONSTER_MASTER,
		)
		val exchanged = tasks.exchange(current)
		current = exchanged.character
		log.info(
			"{} exchanged {} tasks coins for {}.",
			current.name, TaskService.EXCHANGE_COST, exchanged.rewards.describe(),
		)
		current = spendRewards(current, exchanged.rewards.items)
		current = movement.moveToNearest(current, MapContentType.BANK)
		return bank.depositAll(current)
	}

	/**
	 * Use the gold-shaped rewards on the spot (one use call per item code,
	 * the purse collects the gold); everything else stays in the bag for the
	 * bank trip. A catalog read that fails leaves the item banked, not used.
	 */
	private suspend fun spendRewards(character: Character, rewards: List<SimpleItem>): Character {
		var current = character
		for (reward in rewards) {
			val item = try {
				gameApi.docs.items.get(reward.code)
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (failure: Exception) {
				log.warn(
					"{}: could not read the reward \"{}\" — banking it instead of using it: {}",
					current.name, reward.code, failure.message,
				)
				continue
			}
			if (item.effects.none { it.code == GOLD_EFFECT }) continue
			val used = gameApi.actions.characters.use(current.name, reward.code, reward.quantity)
			current = used.character
			log.info("{} used the {} ×\"{}\" reward as gold.", current.name, reward.quantity, reward.code)
		}
		return current
	}

	/** The drawn rewards as one readable line, for the exchange log. */
	private fun Rewards.describe(): String =
		(items.joinToString { "${it.quantity} ×\"${it.code}\"" } + gold.takeIf { it > 0 }?.let { " and $it gold" })
			.ifEmpty { "nothing" }

	companion object {
		/** The item effect that pays gold into the purse when used. */
		private const val GOLD_EFFECT = "gold"

		/** Coins kept banked after an exchange, whatever the redraws ask. */
		private const val COIN_MARGIN = 10

		/** The exchange runs from this many banked coins: the price plus the margin. */
		private val EXCHANGE_THRESHOLD = TaskService.EXCHANGE_COST + COIN_MARGIN
	}
}
