package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.RoamingCombatService
import com.tellenn.artifacts.services.TaskManagementService
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FighterJobTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val cloud = sampleCharacter(name = "Cloud")

	private fun gameApi(): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when (path) {
				"characters/Cloud" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(cloud),
					),
				)

				// No resource drops the chunk items: they are monster drops, the fighter's work.
				"resources" -> respond(
					json.encodeToString(
						DataPage.serializer(Resource.serializer()),
						DataPage(data = emptyList(), total = 0, page = 1, size = 1, pages = 0),
					),
				)

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	@Test
	fun `a monster-drop chunk is ground first and its banked progress reported`() = runTest {
		val api = gameApi()
		val bus = InterCharacterBus()
		bus.queueWork(requester = "Renoir", itemCode = "chicken_wing", quantity = 10)
		val roaming = mock(RoamingCombatService::class.java)
		val taskManagement = mock(TaskManagementService::class.java)
		val bank = mock(BankService::class.java)
		doReturn(emptyMap<String, Int>(), mapOf("chicken_wing" to 10)).`when`(bank).contents()
		doReturn(cloud).`when`(roaming).grind(cloud, "chicken_wing", 10)
		val combatChunks = CombatChunkWork(bus, bank, MaterialCostEstimator(api), roaming)

		FighterJob(api, taskManagement, combatChunks).pass("Cloud")

		verify(roaming).grind(cloud, "chicken_wing", 10)
		verify(taskManagement, never()).work(cloud)
		assertEquals(emptyList(), bus.queue(), "the banked quantity completes the chunk")
	}

	@Test
	fun `an unservable chunk is released for someone who can serve it, and the task cycle runs`() = runTest {
		val api = gameApi()
		val bus = InterCharacterBus()
		bus.queueWork(requester = "Renoir", itemCode = "blue_slimeball", quantity = 2)
		val roaming = mock(RoamingCombatService::class.java)
		val taskManagement = mock(TaskManagementService::class.java)
		val bank = mock(BankService::class.java)
		doReturn(emptyMap<String, Int>()).`when`(bank).contents()
		doThrow(IllegalStateException("No winnable monster")).`when`(roaming).grind(cloud, "blue_slimeball", 2)
		doReturn(cloud).`when`(taskManagement).work(cloud)
		val combatChunks = CombatChunkWork(bus, bank, MaterialCostEstimator(api), roaming)

		FighterJob(api, taskManagement, combatChunks).pass("Cloud")

		assertEquals(listOf("blue_slimeball"), bus.queue().map { it.itemCode }, "the crew's need stays in the pool")
		assertEquals(ChunkState.OPEN, bus.queue().single().state, "released, not locked to the failed character")
		verify(taskManagement).work(cloud)
	}

	@Test
	fun `a character never retries a chunk it already failed to serve`() = runTest {
		val api = gameApi()
		val bus = InterCharacterBus()
		bus.queueWork(requester = "Renoir", itemCode = "blue_slimeball", quantity = 2)
		val roaming = mock(RoamingCombatService::class.java)
		val bank = mock(BankService::class.java)
		doReturn(emptyMap<String, Int>()).`when`(bank).contents()
		doThrow(IllegalStateException("No winnable monster")).`when`(roaming).grind(cloud, "blue_slimeball", 2)
		val combatChunks = CombatChunkWork(bus, bank, MaterialCostEstimator(api), roaming)

		combatChunks.serve(cloud)
		combatChunks.serve(cloud)

		verify(roaming, times(1)).grind(cloud, "blue_slimeball", 2)
	}

	@Test
	fun `without queued work the task cycle runs`() = runTest {
		val bus = InterCharacterBus()
		val roaming = mock(RoamingCombatService::class.java)
		val taskManagement = mock(TaskManagementService::class.java)
		val bank = mock(BankService::class.java)
		doReturn(cloud).`when`(taskManagement).work(cloud)

		val api = gameApi()
		val combatChunks = CombatChunkWork(bus, bank, MaterialCostEstimator(api), roaming)
		FighterJob(api, taskManagement, combatChunks).pass("Cloud")

		verify(taskManagement).work(cloud)
	}
}
