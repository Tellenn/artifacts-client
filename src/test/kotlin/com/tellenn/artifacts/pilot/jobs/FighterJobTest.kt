package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.MaterialCostEstimator
import com.tellenn.artifacts.services.RoamingCombatService
import com.tellenn.artifacts.services.TaskManagementService
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FighterJobTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val cloud = sampleCharacter(name = "Cloud")

	/** A non-null stand-in for Mockito's `any()` matcher on a Kotlin non-null parameter. */
	private fun <T> anyValue(): T = any() as T

	/** A non-null stand-in for Mockito's `eq()` matcher on a Kotlin non-null parameter. */
	private fun <T> eqValue(value: T): T = eq(value) as T

	/** The game API: [resourceDrops] are the item codes a resource drops (empty = everything is a monster drop). */
	private fun gameApi(resourceDrops: Set<String> = emptySet()): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when (path) {
				"characters/Cloud" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(cloud),
					),
				)

				"resources" -> {
					val drop = request.url.parameters["drop"]
					val data = if (drop in resourceDrops) {
						listOf(Resource("Gather spot", drop.orEmpty(), GatheringSkill.WOODCUTTING, 1, emptyList()))
					} else {
						emptyList()
					}

					respond(
						json.encodeToString(
							DataPage.serializer(Resource.serializer()),
							DataPage(data = data, total = data.size, page = 1, size = 1, pages = if (data.isEmpty()) 0 else 1),
						),
					)
				}

				"monsters" -> {
					val drop = request.url.parameters["drop"]
					val data = if (drop == null) emptyList() else listOf(normalMonster(drop))
					respond(
						json.encodeToString(
							DataPage.serializer(Monster.serializer()),
							DataPage(data = data, total = data.size, page = 1, size = 100, pages = if (data.isEmpty()) 0 else 1),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	/** A NORMAL monster dropping [code] — every item here is a solo roam target, never group content. */
	private fun normalMonster(code: String) = Monster(
		name = "Dropper of $code",
		code = "dropper_$code",
		level = 1,
		type = MonsterType.NORMAL,
		hp = 10,
		attackFire = 0,
		attackEarth = 0,
		attackWater = 0,
		attackAir = 0,
		resFire = 0,
		resEarth = 0,
		resWater = 0,
		resAir = 0,
		criticalStrike = 0,
		initiative = 0,
		effects = emptyList(),
		minGold = 0,
		maxGold = 0,
		drops = listOf(DropRate(code = code, rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	/** The combat-chunk lane under test: a group-up that is never posted, over the scripted API. */
	private fun combatLane(bus: InterCharacterBus, api: GameApi, roaming: RoamingCombatService): CombatChunkWork =
		CombatChunkWork(
			bus,
			MaterialCostEstimator(api),
			roaming,
			mock(GroupUpService::class.java),
			api,
			BankService(api, PassthroughBankState(api)),
		)

	@Test
	fun `a monster-drop chunk is ground first and its progress reported from the fighter's own snapshots`() = runTest {
		val api = gameApi()
		val bus = InterCharacterBus()
		bus.queueWork(requester = "Renoir", itemCode = "chicken_wing", quantity = 10)
		val roaming = mock(RoamingCombatService::class.java)
		val taskManagement = mock(TaskManagementService::class.java)
		doAnswer { invocation ->
			val progress = invocation.getArgument<(Character) -> Unit>(3)
			progress(cloud.copy(inventory = listOf(InventorySlot(slot = 0, code = "chicken_wing", quantity = 10))))
			progress(cloud) // the bank trip empties the bag
			cloud
		}.`when`(roaming).grind(eqValue(cloud), eqValue("chicken_wing"), eqValue(10), anyValue())
		val combatChunks = combatLane(bus, api, roaming)

		FighterJob(api, taskManagement, combatChunks, InterruptFlag()).pass("Cloud")

		verify(roaming).grind(eqValue(cloud), eqValue("chicken_wing"), eqValue(10), anyValue())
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
		doThrow(IllegalStateException("No winnable monster"))
			.`when`(roaming).grind(eqValue(cloud), eqValue("blue_slimeball"), eqValue(2), anyValue())
		doReturn(cloud).`when`(taskManagement).work(eqValue(cloud), anyValue())
		val combatChunks = combatLane(bus, api, roaming)

		FighterJob(api, taskManagement, combatChunks, InterruptFlag()).pass("Cloud")

		assertEquals(listOf("blue_slimeball"), bus.queue().map { it.itemCode }, "the crew's need stays in the pool")
		assertEquals(ChunkState.OPEN, bus.queue().single().state, "released, not locked to the failed character")
		verify(taskManagement).work(eqValue(cloud), anyValue())
	}

	@Test
	fun `a failed chunk backs off, then is retried after the backoff`() = runTest {
		val api = gameApi()
		val bus = InterCharacterBus()
		bus.queueWork(requester = "Renoir", itemCode = "blue_slimeball", quantity = 2)
		val roaming = mock(RoamingCombatService::class.java)
		doThrow(IllegalStateException("No winnable monster"))
			.`when`(roaming).grind(eqValue(cloud), eqValue("blue_slimeball"), eqValue(2), anyValue())
		val combatChunks = combatLane(bus, api, roaming)
		var now = Instant.parse("2026-12-21T12:00:00Z")
		combatChunks.clock = Clock.fixed(now, ZoneOffset.UTC)

		combatChunks.serve(cloud)
		combatChunks.serve(cloud)

		verify(roaming, times(1)).grind(eqValue(cloud), eqValue("blue_slimeball"), eqValue(2), anyValue())
		assertFalse(combatChunks.canServe("Cloud"), "the failed item is backed off, not retried at once")

		now = now.plus(CombatChunkWork.RETRY_AFTER).plusSeconds(1)
		combatChunks.clock = Clock.fixed(now, ZoneOffset.UTC)

		assertTrue(combatChunks.canServe("Cloud"), "a gate refusal is a sample, not a life sentence")
		combatChunks.serve(cloud)
		verify(roaming, times(2)).grind(eqValue(cloud), eqValue("blue_slimeball"), eqValue(2), anyValue())
	}

	@Test
	fun `without queued work the task cycle runs`() = runTest {
		val bus = InterCharacterBus()
		val roaming = mock(RoamingCombatService::class.java)
		val taskManagement = mock(TaskManagementService::class.java)
		doReturn(cloud).`when`(taskManagement).work(eqValue(cloud), anyValue())

		val api = gameApi()
		val combatChunks = combatLane(bus, api, roaming)
		FighterJob(api, taskManagement, combatChunks, InterruptFlag()).pass("Cloud")

		verify(taskManagement).work(eqValue(cloud), anyValue())
	}

	@Test
	fun `the crew-help guard is armed during the task without a wake hint and cleared at pass end`() = runTest {
		val api = gameApi()
		val bus = InterCharacterBus()
		val interrupts = InterruptFlag()
		val roaming = mock(RoamingCombatService::class.java)
		val taskManagement = mock(TaskManagementService::class.java)
		var armedDuringTask = false
		doAnswer {
			// The crafter's need appears mid-task, with no wake hint at all.
			bus.queueWork(requester = "Renoir", itemCode = "chicken_wing", quantity = 10)
			armedDuringTask = interrupts.hasStanding("Cloud", CrewHelpGuard.REASON)
			cloud
		}.`when`(taskManagement).work(eqValue(cloud), anyValue())
		val combatChunks = combatLane(bus, api, roaming)

		FighterJob(api, taskManagement, combatChunks, interrupts).pass("Cloud")

		assertTrue(armedDuringTask, "the guard is armed while the task runs")
		assertNull(interrupts.reasonOf("Cloud"), "no one-shot wake hint was involved")
		assertFalse(interrupts.hasStanding("Cloud", CrewHelpGuard.REASON), "cleared at pass end")
	}

	@Test
	fun `the guard refuses while it can help and pauses before the reward trip`() = runTest {
		val bus = InterCharacterBus()
		val interrupts = InterruptFlag()
		val guard = CrewHelpGuard("Cloud", interrupts) { bus.queue().any { it.state == ChunkState.OPEN } }

		// The one-shot wake hint may have been consumed elsewhere: the guard does not depend on it.
		interrupts.request("Cloud", InterruptReason.MATERIAL_REQUEST)
		interrupts.clear("Cloud")

		guard.activate()
		assertNull(interrupts.standingReasonOf("Cloud"), "nothing to help yet")

		bus.queueWork(requester = "Renoir", itemCode = "chicken_wing", quantity = 10)
		assertEquals(CrewHelpGuard.REASON, interrupts.standingReasonOf("Cloud"))

		guard.pause()
		assertNull(interrupts.standingReasonOf("Cloud"), "a completed task is collected first")

		guard.clear()
		assertFalse(interrupts.hasStanding("Cloud", CrewHelpGuard.REASON))
	}

	@Test
	fun `the pass after a yield serves the chunk and the task is not touched again`() = runTest {
		val api = gameApi()
		val bus = InterCharacterBus()
		val interrupts = InterruptFlag()
		val roaming = mock(RoamingCombatService::class.java)
		val taskManagement = mock(TaskManagementService::class.java)
		doAnswer {
			bus.queueWork(requester = "Renoir", itemCode = "chicken_wing", quantity = 10)
			throw PassInterrupted("Cloud", CrewHelpGuard.REASON)
		}.`when`(taskManagement).work(eqValue(cloud), anyValue())
		doAnswer { invocation ->
			val progress = invocation.getArgument<(Character) -> Unit>(3)
			progress(cloud.copy(inventory = listOf(InventorySlot(slot = 0, code = "chicken_wing", quantity = 10))))
			progress(cloud)
			cloud
		}.`when`(roaming).grind(eqValue(cloud), eqValue("chicken_wing"), eqValue(10), anyValue())
		val combatChunks = combatLane(bus, api, roaming)
		val fighter = FighterJob(api, taskManagement, combatChunks, interrupts)

		assertFailsWith<PassInterrupted> { fighter.pass("Cloud") }
		fighter.pass("Cloud")

		verify(roaming).grind(eqValue(cloud), eqValue("chicken_wing"), eqValue(10), anyValue())
		verify(taskManagement, times(1)).work(eqValue(cloud), anyValue())
		assertEquals(emptyList(), bus.queue(), "the chunk was served")
	}

	@Test
	fun `a transient serve failure backs off instead of re-arming the guard at once`() = runTest {
		val api = gameApi()
		val bus = InterCharacterBus()
		bus.queueWork(requester = "Renoir", itemCode = "chicken_wing", quantity = 10)
		val interrupts = InterruptFlag()
		val roaming = mock(RoamingCombatService::class.java)
		doThrow(RuntimeException("network blip"))
			.`when`(roaming).grind(eqValue(cloud), eqValue("chicken_wing"), eqValue(10), anyValue())
		val taskManagement = mock(TaskManagementService::class.java)
		var armedDuringTask = true
		doAnswer {
			armedDuringTask = interrupts.hasStanding("Cloud", CrewHelpGuard.REASON)
			cloud
		}.`when`(taskManagement).work(eqValue(cloud), anyValue())
		val combatChunks = combatLane(bus, api, roaming)

		FighterJob(api, taskManagement, combatChunks, interrupts).pass("Cloud")

		assertFalse(armedDuringTask, "the pass after a failed serve does not re-arm the guard")
		assertEquals(ChunkState.OPEN, bus.queue().single().state, "the crew's need stays in the pool")
	}

	@Test
	fun `canServe ignores resource chunks, locked chunks and items already failed`() = runTest {
		val api = gameApi(resourceDrops = setOf("ash_wood"))
		val bus = InterCharacterBus()
		val roaming = mock(RoamingCombatService::class.java)
		val combatChunks = combatLane(bus, api, roaming)

		bus.queueWork(requester = "Renoir", itemCode = "ash_wood", quantity = 10)
		assertFalse(combatChunks.canServe("Cloud"), "a gatherer's chunk is not combat work")

		bus.queueWork(requester = "Renoir", itemCode = "chicken_wing", quantity = 10)
		assertTrue(combatChunks.canServe("Cloud"))
		bus.claim("Tellenn") { it.itemCode == "chicken_wing" }
		assertFalse(combatChunks.canServe("Cloud"), "a locked chunk is covered")

		val other = InterCharacterBus()
		other.queueWork(requester = "Renoir", itemCode = "blue_slimeball", quantity = 2)
		val failing = combatLane(other, api, roaming)
		doThrow(IllegalStateException("No winnable monster"))
			.`when`(roaming).grind(eqValue(cloud), eqValue("blue_slimeball"), eqValue(2), anyValue())
		failing.serve(cloud)
		assertFalse(failing.canServe("Cloud"), "a failed item is backed off")
	}
}
