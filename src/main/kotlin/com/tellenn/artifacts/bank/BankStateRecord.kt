package com.tellenn.artifacts.bank

import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.repository.MongoRepository
import java.time.Instant

/**
 * The account bank as known locally, persisted in the `bank_state` collection:
 * item code → quantity, the bank's gold and the time of the last full sync.
 *
 * A cache, never the source of truth: the game owns the bank, every bank
 * action carries its own delta, and any doubt is repaired by a resync
 * ([MongoBankState.resync]).
 */
@Document("bank_state")
class BankStateRecord {
	@Id
	var id: String = ACCOUNT_ID
	var items: MutableMap<String, Int> = mutableMapOf()
	var gold: Int = 0
	var syncedAt: Instant = Instant.EPOCH

	constructor()

	constructor(id: String, items: MutableMap<String, Int>, gold: Int, syncedAt: Instant) {
		this.id = id
		this.items = items
		this.gold = gold
		this.syncedAt = syncedAt
	}

	companion object {
		/** One bank per account: the single document's id. */
		const val ACCOUNT_ID: String = "account"
	}
}

/** The local bank state's Mongo collection. */
interface BankStateRepository : MongoRepository<BankStateRecord, String>
