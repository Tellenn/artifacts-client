package com.tellenn.artifacts.bank

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.model.shared.SimpleItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock

/**
 * Mongo-backed [BankState] (roadmap #17) — the bank answered locally instead
 * of draining the `/my/bank/items` quota on every read.
 *
 * Policy: the first bank interaction of a process syncs the whole bank once
 * from the game (main does an unconditional sync every boot; a lazy first
 * touch is the same read without a boot hook), then Mongo answers. Successful
 * bank actions keep it exact by applying their deltas; a failed one resyncs
 * it ([BankService][com.tellenn.artifacts.services.BankService] calls
 * [resync]). A state write failure is logged and never breaks gameplay: the
 * next read resyncs.
 */
@Service
class MongoBankState(
	private val repository: BankStateRepository,
	private val gameApi: GameApi,
	private val clock: Clock = Clock.systemUTC(),
) : BankState {

	private val log = LoggerFactory.getLogger(MongoBankState::class.java)
	private val mutex = Mutex()

	@Volatile
	private var syncedThisRun = false

	override suspend fun contents(): Map<String, Int> = snapshot().items.toMap()

	override suspend fun gold(): Int = snapshot().gold

	override suspend fun resync() {
		mutex.withLock { syncLocked() }
	}

	override suspend fun deposited(items: List<SimpleItem>, gold: Int) = update { record ->
		items.forEach { record.items.merge(it.code, it.quantity, Int::plus) }
		record.gold += gold
	}

	override suspend fun withdrawn(items: List<SimpleItem>, gold: Int) = update { record ->
		items.forEach { item ->
			val left = (record.items[item.code] ?: 0) - item.quantity
			if (left > 0) record.items[item.code] = left else record.items.remove(item.code)
		}
		record.gold -= gold
	}

	/** The local state, synced once per process (and again whenever a sync was lost). */
	private suspend fun snapshot(): BankStateRecord {
		if (syncedThisRun) load()?.let { return it }
		return mutex.withLock {
			val existing = load()
			if (syncedThisRun && existing != null) existing else syncLocked()
		}
	}

	/** Applies one action delta; a failure only drops the sync flag so the next read repairs it. */
	private suspend fun update(change: (BankStateRecord) -> Unit) {
		try {
			mutex.withLock {
				val record = if (syncedThisRun) load() else null
				val base = record ?: syncLocked()
				change(base)
				save(base)
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			log.warn("Local bank state update failed; the next bank read will resync it from the game.", e)
			syncedThisRun = false
		}
	}

	/** Full read from the game, saved locally. The caller must hold [mutex]. */
	private suspend fun syncLocked(): BankStateRecord {
		syncedThisRun = false
		val record = BankStateRecord(
			id = BankStateRecord.ACCOUNT_ID,
			items = gameApi.readBankContents().toMutableMap(),
			gold = gameApi.readBankGold(),
			syncedAt = clock.instant(),
		)
		save(record)
		syncedThisRun = true
		return record
	}

	private suspend fun load(): BankStateRecord? = withContext(Dispatchers.IO) {
		repository.findById(BankStateRecord.ACCOUNT_ID).orElse(null)
	}

	private suspend fun save(record: BankStateRecord): BankStateRecord = withContext(Dispatchers.IO) {
		repository.save(record)
	}
}
