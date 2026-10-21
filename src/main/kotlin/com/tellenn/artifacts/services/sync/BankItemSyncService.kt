package com.tellenn.artifacts.services.sync

import com.tellenn.artifacts.clients.BankClient
import com.tellenn.artifacts.db.documents.BankItemDocument
import com.tellenn.artifacts.db.repositories.BankItemRepository
import com.tellenn.artifacts.db.repositories.ItemRepository
import com.tellenn.artifacts.models.SimpleItem
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class BankItemSyncService(
    private val itemRepository: ItemRepository,
    private val bankClient: BankClient,
    private val bankRepository: BankItemRepository
) {
    private val logger = LoggerFactory.getLogger(BankItemSyncService::class.java)

    /**
     * Replaces the bankItems collection with the bank content returned by the API.
     * Handles pagination to fetch all pages.
     *
     * Every page is fetched before the collection is touched, so a failed or interrupted
     * fetch can never leave a truncated bank cache behind. Bank items missing from the
     * items collection (typically an item added by a server update before the item sync
     * ran) are skipped with a warning instead of failing the whole sync.
     *
     * @return The number of items synced
     */
    @Transactional
    fun syncAllItems(): Int {
        logger.debug("Starting bank sync process")

        // Collect every page first: nothing is deleted until the full dataset is in hand.
        val bankedItems = mutableListOf<SimpleItem>()
        var response = bankClient.getBankedItems()
        bankedItems.addAll(response.data)

        while (response.pages > response.page) {
            response = bankClient.getBankedItems(page = response.page + 1)
            bankedItems.addAll(response.data)
        }

        // Resolve item details once instead of scanning the list for every bank entry.
        val itemsByCode = itemRepository.findAll().associateBy { it.code }

        val documents = bankedItems.mapNotNull { bankedItem ->
            val matchingItem = itemsByCode[bankedItem.code]
            if (matchingItem == null) {
                logger.warn("Bank item '{}' is missing from the items collection, skipping it", bankedItem.code)
                null
            } else {
                BankItemDocument.fromItemDetails(matchingItem, bankedItem.quantity)
            }
        }

        logger.debug("Replacing bank collection with {} items", documents.size)
        bankRepository.deleteAll()
        bankRepository.saveAll(documents)

        logger.debug("Bank sync completed")

        return documents.size
    }
}
