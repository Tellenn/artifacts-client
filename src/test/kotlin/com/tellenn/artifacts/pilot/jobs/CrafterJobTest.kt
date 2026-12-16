package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.account.PendingItem
import com.tellenn.artifacts.api.model.account.PendingItemSource
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.pilot.CharacterRoster
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CraftProgressionService
import com.tellenn.artifacts.services.HuntFallback
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.PendingItemsService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration

class CrafterJobTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val crafter = sampleCharacter(name = "Renoir")
	private val crew = CharacterRoster.all.map { sampleCharacter(name = it.name) }

	private fun gameApi(): GameApi {
		val byName = (crew + crafter).associateBy { it.name }
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when {
				path == "my/characters" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(ListSerializer(Character.serializer())),
						GameEnvelope(crew),
					),
				)

				path.startsWith("characters/") -> {
					val name = path.removePrefix("characters/")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Character.serializer()),
							GameEnvelope(byName.getValue(name)),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	private suspend fun job(
		worked: Boolean,
		hunts: MutableList<Character>,
		bossOnly: List<String> = emptyList(),
		groupUp: GroupUpService = mock(GroupUpService::class.java),
		combatOutcome: CombatChunkWork.Outcome = CombatChunkWork.Outcome.NONE,
		gathers: Boolean = false,
		pendingMaterials: Set<String> = emptySet(),
		waits: MutableList<Duration> = mutableListOf(),
		objective: PassObjective = PassObjective.NONE,
	): CrafterJob {
		val taskGear = mock(TaskGearService::class.java)
		val progression = mock(CraftProgressionService::class.java)
		val movement = mock(MovementService::class.java)
		val bank = mock(BankService::class.java)
		val pending = mock(PendingItemsService::class.java)
		val combat = mock(CombatChunkWork::class.java)
		val gather = mock(ResourceProduction::class.java)
		val after = crafter.copy(gold = 42)
		doReturn(crafter).`when`(movement).moveToNearest(crafter, MapContentType.BANK)
		doReturn(crafter).`when`(bank).depositAll(crafter)
		doReturn(emptyList<PendingItem>()).`when`(pending).pending()
		doReturn(crafter).`when`(taskGear).equipWisdomGear(crafter)
		doReturn(CraftProgressionService.CraftPassOutcome(after, worked, bossOnly, pendingMaterials))
			.`when`(progression).work(crafter, crew)
		doReturn(combatOutcome).`when`(combat).serve(after, objective)
		doReturn(gathers).`when`(gather).servePool(after, objective)
		return CrafterJob(
			gameApi(),
			movement,
			bank,
			pending,
			taskGear,
			progression,
			groupUp,
			combat,
			gather,
			HuntFallback { character -> hunts += character; character },
		).also { it.wait = { duration -> waits += duration } }
	}

	@Test
	fun `a crafter with nothing to craft hunts a task`() = runTest {
		val hunts = mutableListOf<Character>()

		job(worked = false, hunts).pass("Renoir")

		assertEquals(
			listOf(crafter.copy(gold = 42)),
			hunts,
			"nothing crafted → the task fallback runs on the post-pass character",
		)
	}

	@Test
	fun `a crafter with nothing pending hunts to level up, not for materials`() = runTest {
		val hunts = mutableListOf<Character>()
		val labels = mutableListOf<String>()
		val objective = PassObjective { labels += it }

		job(worked = false, hunts, objective = objective).pass("Renoir", objective)

		assertEquals(1, hunts.size)
		assertEquals("Je fais une tâche pour m'entraîner", labels.last(), "the label names the real reason")
	}

	@Test
	fun `a crafter waiting on the crew's materials does not hunt`() = runTest {
		val hunts = mutableListOf<Character>()
		val waits = mutableListOf<Duration>()
		val labels = mutableListOf<String>()
		val objective = PassObjective { labels += it }

		job(worked = false, hunts, pendingMaterials = setOf("cowhide"), waits = waits, objective = objective)
			.pass("Renoir", objective)

		assertTrue(hunts.isEmpty(), "the crew is already gathering the materials: no task pass")
		assertEquals(listOf(CrafterJob.WAIT_INTERVAL), waits)
		assertEquals("J'attends les matériaux de l'équipe", labels.last())
	}

	@Test
	fun `the wait for the crew's materials is bounded`() = runTest {
		val hunts = mutableListOf<Character>()
		val waits = mutableListOf<Duration>()
		val bounded = job(worked = false, hunts, pendingMaterials = setOf("cowhide"), waits = waits)

		repeat(CrafterJob.MAX_WAIT_PASSES) { bounded.pass("Renoir") }

		assertTrue(hunts.isEmpty(), "every pass inside the budget waits")
		assertEquals(CrafterJob.MAX_WAIT_PASSES, waits.size)

		bounded.pass("Renoir")

		assertEquals(1, hunts.size, "after the budget the crafter trains instead of idling forever")
	}

	@Test
	fun `a crafter with nothing to craft serves a combat chunk before hunting`() = runTest {
		val hunts = mutableListOf<Character>()

		job(worked = false, hunts, combatOutcome = CombatChunkWork.Outcome.WORKED).pass("Renoir")

		assertTrue(hunts.isEmpty(), "the pool's combat work comes before the task fallback")
	}

	@Test
	fun `a crafter with no combat work gathers a pool chunk before hunting`() = runTest {
		val hunts = mutableListOf<Character>()

		job(worked = false, hunts, gathers = true).pass("Renoir")

		assertTrue(hunts.isEmpty(), "an open gathering chunk is served before the task fallback")
	}

	@Test
	fun `a crafter that crafted something does not hunt`() = runTest {
		val hunts = mutableListOf<Character>()

		job(worked = true, hunts).pass("Renoir")

		assertTrue(hunts.isEmpty(), "real crafting work is never pre-empted by a task")
	}

	@Test
	fun `a boss-suppliable need is requested instead of hunting`() = runTest {
		val hunts = mutableListOf<Character>()
		val groupUp = mock(GroupUpService::class.java)
		doReturn(true).`when`(groupUp).requestBossFor("copper_sword", crafter.copy(gold = 42))

		job(worked = false, hunts, bossOnly = listOf("copper_sword"), groupUp = groupUp).pass("Renoir")

		assertTrue(hunts.isEmpty(), "the group-up request replaces the task fallback")
	}

	@Test
	fun `a boss the team cannot beat falls back to hunting`() = runTest {
		val hunts = mutableListOf<Character>()
		val groupUp = mock(GroupUpService::class.java)
		doReturn(false).`when`(groupUp).requestBossFor("copper_sword", crafter.copy(gold = 42))

		job(worked = false, hunts, bossOnly = listOf("copper_sword"), groupUp = groupUp).pass("Renoir")

		assertEquals(1, hunts.size, "no winnable boss → the task fallback still runs")
	}

	@Test
	fun `pending deliveries are claimed and banked at the start of the pass`() = runTest {
		val taskGear = mock(TaskGearService::class.java)
		val progression = mock(CraftProgressionService::class.java)
		val movement = mock(MovementService::class.java)
		val bank = mock(BankService::class.java)
		val pending = mock(PendingItemsService::class.java)
		val claimed = crafter.copy(inventory = listOf(InventorySlot(0, "sonnengott_coin", 1)))
		val delivery = PendingItem(
			id = "p1",
			account = "tellenn",
			source = PendingItemSource.RAID,
			description = "Raid damage reward",
			items = listOf(SimpleItem("sonnengott_coin", 1)),
			createdAt = "2026-12-08T00:00:00Z",
		)
		doReturn(crafter).`when`(movement).moveToNearest(crafter, MapContentType.BANK)
		doReturn(crafter).`when`(bank).depositAll(crafter)
		doReturn(claimed).`when`(bank).depositAll(claimed)
		doReturn(listOf(delivery)).`when`(pending).pending()
		doReturn(claimed).`when`(pending).claim(crafter, "p1")
		doReturn(claimed).`when`(taskGear).equipWisdomGear(claimed)
		doReturn(CraftProgressionService.CraftPassOutcome(claimed, worked = true))
			.`when`(progression).work(claimed, crew)

		CrafterJob(
			gameApi(),
			movement,
			bank,
			pending,
			taskGear,
			progression,
			mock(GroupUpService::class.java),
			mock(CombatChunkWork::class.java),
			mock(ResourceProduction::class.java),
			HuntFallback { it },
		).pass("Renoir")

		verify(pending).claim(crafter, "p1")
		verify(bank).depositAll(claimed)
	}
}
