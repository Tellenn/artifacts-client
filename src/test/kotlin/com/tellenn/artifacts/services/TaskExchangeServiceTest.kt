package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.GameError
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.support.sampleCharacter
import kotlinx.coroutines.test.runTest
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import kotlin.test.Test
import kotlin.test.assertEquals

class TaskExchangeServiceTest {

	private val gameApi = mock(GameApi::class.java)
	private val movement = mock(MovementService::class.java)
	private val bank = mock(BankService::class.java)
	private val tasks = mock(TaskService::class.java)
	private val service = TaskExchangeService(gameApi, movement, bank, tasks)

	/** Cloud as the task cycle leaves him: banked at a bank, empty bag. */
	private val cloud = sampleCharacter(name = CharacterRoster.CLOUD.name)

	@Test
	fun `only Cloud exchanges - everyone else finishes the task untouched`() = runTest {
		val renoir = sampleCharacter(name = "Renoir")
		doReturn(mapOf(TaskService.TASKS_COIN to 100)).`when`(bank).contents()

		assertEquals(renoir, service.exchangeAfterTask(renoir))

		verifyNoInteractions(movement, tasks)
	}

	@Test
	fun `the exchange waits for the margin - the bank holds too few coins`() = runTest {
		doReturn(mapOf(TaskService.TASKS_COIN to 15)).`when`(bank).contents()

		assertEquals(cloud, service.exchangeAfterTask(cloud))

		verifyNoInteractions(movement, tasks)
	}

	@Test
	fun `a coin withdrawal that raced away skips the exchange, not the pass`() = runTest {
		doReturn(mapOf(TaskService.TASKS_COIN to 16)).`when`(bank).contents()
		doThrow(
			BankStockShortfall(
				listOf(SimpleItem(TaskService.TASKS_COIN, TaskService.EXCHANGE_COST)),
				GameApiException(478, GameError(478, "Missing required item(s).")),
			),
		).`when`(bank).withdraw(cloud, listOf(SimpleItem(TaskService.TASKS_COIN, TaskService.EXCHANGE_COST)))

		assertEquals(cloud, service.exchangeAfterTask(cloud))

		verifyNoInteractions(movement, tasks)
	}
}
