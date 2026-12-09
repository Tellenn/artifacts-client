package com.tellenn.artifacts.support

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.bank.BankState
import com.tellenn.artifacts.bank.readBankContents
import com.tellenn.artifacts.bank.readBankGold

/**
 * A [BankState] with no memory: every read goes to the game (the pre-#17
 * behavior) and action deltas are dropped. API-facing tests keep asserting
 * exactly what they did on the wire.
 */
class PassthroughBankState(private val gameApi: GameApi) : BankState {

	override suspend fun contents(): Map<String, Int> = gameApi.readBankContents()

	override suspend fun gold(): Int = gameApi.readBankGold()

	override suspend fun resync() = Unit

	override suspend fun deposited(items: List<SimpleItem>, gold: Int) = Unit

	override suspend fun withdrawn(items: List<SimpleItem>, gold: Int) = Unit
}
