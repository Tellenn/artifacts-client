package com.tellenn.artifacts.api.actions

import com.tellenn.artifacts.api.ActionApiBase
import com.tellenn.artifacts.api.CharacterTimegates
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.bank.BankExpansionActionData
import com.tellenn.artifacts.api.model.bank.BankGoldActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.bank.DepositWithdrawGoldRequest
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.ge.GeBuyOrderCreationRequest
import com.tellenn.artifacts.api.model.ge.GeBuyOrderRequest
import com.tellenn.artifacts.api.model.ge.GeCancelOrderRequest
import com.tellenn.artifacts.api.model.ge.GeCreateOrderActionData
import com.tellenn.artifacts.api.model.ge.GeFillBuyOrderRequest
import com.tellenn.artifacts.api.model.ge.GeOrderCreationRequest
import com.tellenn.artifacts.api.model.ge.GeTransactionActionData
import com.tellenn.artifacts.api.model.give.AcceptOfferingActionData
import com.tellenn.artifacts.api.model.give.AcceptOfferingRequest
import com.tellenn.artifacts.api.model.give.ChangeSkinActionData
import com.tellenn.artifacts.api.model.give.ChangeSkinRequest
import com.tellenn.artifacts.api.model.give.ClaimItemActionData
import com.tellenn.artifacts.api.model.give.CompleteOfferingActionData
import com.tellenn.artifacts.api.model.give.CompleteOfferingRequest
import com.tellenn.artifacts.api.model.give.DeleteItemActionData
import com.tellenn.artifacts.api.model.give.DeleteItemRequest
import com.tellenn.artifacts.api.model.give.GiveGoldActionData
import com.tellenn.artifacts.api.model.give.GiveGoldRequest
import com.tellenn.artifacts.api.model.give.GiveItemActionData
import com.tellenn.artifacts.api.model.give.GiveItemsRequest
import com.tellenn.artifacts.api.model.give.RenameActionData
import com.tellenn.artifacts.api.model.give.RenameCharacterRequest
import com.tellenn.artifacts.api.model.npc.NpcMerchantBuyRequest
import com.tellenn.artifacts.api.model.npc.NpcTransactionActionData
import com.tellenn.artifacts.api.model.task.RewardActionData
import com.tellenn.artifacts.api.model.task.TaskActionData
import com.tellenn.artifacts.api.model.task.TaskCancelledActionData
import com.tellenn.artifacts.api.model.task.TaskTradeActionData
import com.tellenn.artifacts.api.model.task.TaskTradeRequest

/** Bank actions (`/my/{name}/action/bank/...`): gold/item deposits and withdrawals, expansion. */
class BankActionsApi(
	http: GameApiHttp,
	timegates: CharacterTimegates,
) : ActionApiBase(http, timegates) {

	/** "Deposit gold in a bank on the character's map." */
	suspend fun depositGold(character: String, quantity: Int): BankGoldActionData =
		act(character) {
			http.post("my/$character/action/bank/deposit/gold", http.encode(DepositWithdrawGoldRequest(quantity)))
		}

	/** "Deposit multiple items in a bank on the character's map." */
	suspend fun depositItem(character: String, items: List<SimpleItem>): BankItemActionData =
		act(character) {
			http.post("my/$character/action/bank/deposit/item", http.encode(items))
		}

	/** "Take items from your bank and put them in the character's inventory." */
	suspend fun withdrawItem(character: String, items: List<SimpleItem>): BankItemActionData =
		act(character) {
			http.post("my/$character/action/bank/withdraw/item", http.encode(items))
		}

	/** "Withdraw gold from your bank." */
	suspend fun withdrawGold(character: String, quantity: Int): BankGoldActionData =
		act(character) {
			http.post("my/$character/action/bank/withdraw/gold", http.encode(DepositWithdrawGoldRequest(quantity)))
		}

	/** "Buy a 20 slots bank expansion." */
	suspend fun buyExpansion(character: String): BankExpansionActionData =
		act(character) {
			http.post("my/$character/action/bank/buy_expansion", null)
		}
}

/** NPC merchant actions (`/my/{name}/action/npc/...`): buy and sell. */
class NpcActionsApi(
	http: GameApiHttp,
	timegates: CharacterTimegates,
) : ActionApiBase(http, timegates) {

	/** "Buy an item from an NPC on the character's map." */
	suspend fun buy(character: String, code: String, quantity: Int): NpcTransactionActionData =
		act(character) {
			http.post("my/$character/action/npc/buy", http.encode(NpcMerchantBuyRequest(code, quantity)))
		}

	/** "Sell an item to an NPC on the character's map." */
	suspend fun sell(character: String, code: String, quantity: Int): NpcTransactionActionData =
		act(character) {
			http.post("my/$character/action/npc/sell", http.encode(NpcMerchantBuyRequest(code, quantity)))
		}
}

/** Grand Exchange actions (`/my/{name}/action/grandexchange/...`): buy, fill, create orders, cancel. */
class GrandExchangeActionsApi(
	http: GameApiHttp,
	timegates: CharacterTimegates,
) : ActionApiBase(http, timegates) {

	/** "Buy an item at the Grand Exchange on the character's map." */
	suspend fun buy(character: String, id: String, quantity: Int): GeTransactionActionData =
		act(character) {
			http.post("my/$character/action/grandexchange/buy", http.encode(GeBuyOrderRequest(id, quantity)))
		}

	/** "Create a sell order at the Grand Exchange on the character's map." */
	suspend fun createSellOrder(character: String, code: String, quantity: Int, price: Int): GeCreateOrderActionData =
		act(character) {
			http.post(
				"my/$character/action/grandexchange/create_sell_order",
				http.encode(GeOrderCreationRequest(code, quantity, price)),
			)
		}

	/** "Cancel an order (sell or buy) at the Grand Exchange on the character's map." */
	suspend fun cancel(character: String, id: String): GeTransactionActionData =
		act(character) {
			http.post("my/$character/action/grandexchange/cancel", http.encode(GeCancelOrderRequest(id)))
		}

	/** "Create a buy order at the Grand Exchange on the character's map." */
	suspend fun createBuyOrder(character: String, code: String, quantity: Int, price: Int): GeCreateOrderActionData =
		act(character) {
			http.post(
				"my/$character/action/grandexchange/create_buy_order",
				http.encode(GeBuyOrderCreationRequest(code, quantity, price)),
			)
		}

	/** "Sell items to an existing buy order at the Grand Exchange on the character's map." */
	suspend fun fill(character: String, id: String, quantity: Int): GeTransactionActionData =
		act(character) {
			http.post("my/$character/action/grandexchange/fill", http.encode(GeFillBuyOrderRequest(id, quantity)))
		}
}

/** Task actions (`/my/{name}/action/task/...`): new, complete, exchange, trade, cancel. */
class TaskActionsApi(
	http: GameApiHttp,
	timegates: CharacterTimegates,
) : ActionApiBase(http, timegates) {

	/** "Complete a task." */
	suspend fun complete(character: String): RewardActionData =
		act(character) {
			http.post("my/$character/action/task/complete", null)
		}

	/** "Exchange 6 tasks coins for a random reward." */
	suspend fun exchange(character: String): RewardActionData =
		act(character) {
			http.post("my/$character/action/task/exchange", null)
		}

	/** "Accepting a new task." */
	suspend fun new(character: String): TaskActionData =
		act(character) {
			http.post("my/$character/action/task/new", null)
		}

	/** "Trading items with a Tasks Master." */
	suspend fun trade(character: String, code: String, quantity: Int): TaskTradeActionData =
		act(character) {
			http.post("my/$character/action/task/trade", http.encode(TaskTradeRequest(code, quantity)))
		}

	/** "Cancel a task for 1 tasks coin." */
	suspend fun cancel(character: String): TaskCancelledActionData =
		act(character) {
			http.post("my/$character/action/task/cancel", null)
		}
}

/** Inter-character and item actions: give gold/items, claim pending, delete, rename, change skin, offerings. */
class GiveActionsApi(
	http: GameApiHttp,
	timegates: CharacterTimegates,
) : ActionApiBase(http, timegates) {

	/** "Give gold to another character in your account on the same map." */
	suspend fun giveGold(character: String, quantity: Int, receiver: String): GiveGoldActionData =
		act(character) {
			http.post("my/$character/action/give/gold", http.encode(GiveGoldRequest(quantity, receiver)))
		}

	/** "Give items to another character in your account on the same map." */
	suspend fun giveItem(character: String, items: List<SimpleItem>, receiver: String): GiveItemActionData =
		act(character) {
			http.post("my/$character/action/give/item", http.encode(GiveItemsRequest(items, receiver)))
		}

	/** "Claim a pending item with a specific character." */
	suspend fun claimItem(character: String, id: String): ClaimItemActionData =
		act(character) {
			http.post("my/$character/action/claim_item/$id", null)
		}

	/** "Delete an item from your character's inventory." */
	suspend fun delete(character: String, code: String, quantity: Int): DeleteItemActionData =
		act(character) {
			http.post("my/$character/action/delete", http.encode(DeleteItemRequest(code, quantity)))
		}

	/** "Change the skin of your character." */
	suspend fun changeSkin(character: String, skin: String): ChangeSkinActionData =
		act(character) {
			http.post("my/$character/action/change_skin", http.encode(ChangeSkinRequest(skin)))
		}

	/** "Rename a character. An active membership is required." */
	suspend fun rename(character: String, name: String): RenameActionData =
		act(character) {
			http.post("my/$character/action/rename", http.encode(RenameCharacterRequest(name)))
		}

	/** "Accept one offering in a daily category and activate its favor." */
	suspend fun acceptOffering(character: String, offeringId: String): AcceptOfferingActionData =
		act(character) {
			http.post("my/$character/action/offering/accept", http.encode(AcceptOfferingRequest(offeringId)))
		}

	/** "Complete a previously accepted offering and receive its XP reward." */
	suspend fun completeOffering(character: String, offeringId: String): CompleteOfferingActionData =
		act(character) {
			http.post("my/$character/action/offering", http.encode(CompleteOfferingRequest(offeringId)))
		}
}
