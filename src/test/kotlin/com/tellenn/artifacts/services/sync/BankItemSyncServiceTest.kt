package com.tellenn.artifacts.services.sync

import com.tellenn.artifacts.clients.BankClient
import com.tellenn.artifacts.clients.responses.ArtifactsArrayResponseBody
import com.tellenn.artifacts.db.documents.BankItemDocument
import com.tellenn.artifacts.db.repositories.BankItemRepository
import com.tellenn.artifacts.db.repositories.ItemRepository
import com.tellenn.artifacts.models.ItemDetails
import com.tellenn.artifacts.models.SimpleItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class BankItemSyncServiceTest {

    private lateinit var itemRepository: ItemRepository
    private lateinit var bankClient: BankClient
    private lateinit var bankRepository: BankItemRepository
    private lateinit var service: BankItemSyncService

    @BeforeEach
    fun setUp() {
        itemRepository = mock(ItemRepository::class.java)
        bankClient = mock(BankClient::class.java)
        bankRepository = mock(BankItemRepository::class.java)
        service = BankItemSyncService(itemRepository, bankClient, bankRepository)
    }

    private fun item(code: String) = ItemDetails(
        code = code,
        name = "name_$code",
        description = "description_$code",
        type = "resource",
        subtype = "none",
        level = 1,
        tradeable = true,
        recyclable = false,
        craft = null,
        effects = null,
        conditions = null,
    )

    @Suppress("UNCHECKED_CAST")
    private fun captureSaveAll(): ArgumentCaptor<List<BankItemDocument>> {
        val captor = ArgumentCaptor.forClass(List::class.java) as ArgumentCaptor<List<BankItemDocument>>
        verify(bankRepository).saveAll(captor.capture())
        return captor
    }

    @Test
    fun `syncAllItems skips bank items missing from the items collection`() {
        `when`(itemRepository.findAll()).thenReturn(listOf(item("known")))
        `when`(bankClient.getBankedItems(itemCode = isNull(), page = anyInt()))
            .thenReturn(
                ArtifactsArrayResponseBody(
                    listOf(SimpleItem("known", 3), SimpleItem("brand_new_item", 7)),
                    total = 2, page = 1, size = 50, pages = 1,
                )
            )

        val count = service.syncAllItems()

        assertEquals(1, count)
        val saved = captureSaveAll().value
        assertEquals(listOf("known"), saved.map { it.code })
        assertEquals(3, saved.single().quantity)
        verify(bankRepository).deleteAll()
    }

    @Test
    fun `syncAllItems fetches every page before replacing the collection`() {
        `when`(itemRepository.findAll()).thenReturn(listOf(item("a"), item("b"), item("c")))
        `when`(bankClient.getBankedItems(itemCode = isNull(), page = eq(1)))
            .thenReturn(
                ArtifactsArrayResponseBody(
                    listOf(SimpleItem("a", 1), SimpleItem("b", 2)),
                    total = 3, page = 1, size = 2, pages = 2,
                )
            )
        `when`(bankClient.getBankedItems(itemCode = isNull(), page = eq(2)))
            .thenReturn(
                ArtifactsArrayResponseBody(
                    listOf(SimpleItem("c", 3)),
                    total = 3, page = 2, size = 2, pages = 2,
                )
            )

        val count = service.syncAllItems()

        assertEquals(3, count)
        assertEquals(listOf("a", "b", "c"), captureSaveAll().value.map { it.code })
        verify(bankRepository).deleteAll()
    }

    @Test
    fun `syncAllItems leaves the collection untouched when a page fetch fails`() {
        `when`(bankClient.getBankedItems(itemCode = isNull(), page = eq(1)))
            .thenReturn(
                ArtifactsArrayResponseBody(
                    listOf(SimpleItem("a", 1)),
                    total = 2, page = 1, size = 1, pages = 2,
                )
            )
        `when`(bankClient.getBankedItems(itemCode = isNull(), page = eq(2)))
            .thenThrow(IllegalStateException("API unavailable"))

        assertThrows(IllegalStateException::class.java) { service.syncAllItems() }

        verify(bankRepository, never()).deleteAll()
        verify(bankRepository, never()).saveAll(anyList())
    }
}
