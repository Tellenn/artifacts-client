package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.SkillActionData
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.Drop
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.SkillDetails
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class GatheringServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val capacity = 3

	/**
	 * A [GameApi] whose every gathering call drops one ore into a new slot —
	 * the game's unstacked inventory — so the character fills slot by slot.
	 */
	private fun gameApi(bag: Int = capacity): Pair<GameApi, MutableList<String>> {
		val requests = mutableListOf<String>()
		var harvested = 0
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path
			when (path) {
				"my/Kepo/action/gathering" -> {
					harvested++
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = Cooldown(
										totalSeconds = 1,
										remainingSeconds = 1,
										startedAt = "2026-12-02T00:00:00Z",
										expiration = "2026-12-02T00:00:01Z",
									),
									details = SkillDetails(xp = 1, items = listOf(Drop(code = "copper_ore", quantity = 1))),
									character = sampleCharacter(
										name = "Kepo",
										inventory = (0 until harvested).map {
											InventorySlot(slot = it, code = "copper_ore", quantity = 1)
										},
									).copy(inventoryMaxItems = bag),
								),
							),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		return GameApi(GameApiConfig(), http) to requests
	}

	@Test
	fun `gathering repeats until the bag reaches its unload threshold`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = capacity)

		val after = GatheringService(gameApi).gatherUntilNearFull(character)

		assertEquals(InventoryFill.target(character), requests.size, "one harvest per slot up to the threshold, never the full bag")
		assertEquals(InventoryFill.target(character), after.inventory.size)
	}

	@Test
	fun `the unload threshold is 80 percent of the bag`() = runTest {
		val (gameApi, requests) = gameApi(bag = 10)
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = 10)

		GatheringService(gameApi).gatherUntilNearFull(character)

		assertEquals(8, requests.size, "10 slots at 80% = 8, leaving two slots of margin")
	}

	@Test
	fun `gathering stops at the requested slot target, not the full bag`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = capacity)

		val after = GatheringService(gameApi).gatherUntil(character, target = 1)

		assertEquals(1, requests.size, "stops at the target even though slots are still free")
		assertEquals(1, after.inventory.size)
	}

	@Test
	fun `a target at or above capacity is capped at the unload threshold`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(name = "Kepo").copy(inventoryMaxItems = capacity)

		GatheringService(gameApi).gatherUntil(character, target = capacity + 5)

		assertEquals(InventoryFill.target(character), requests.size, "the target can never push past the threshold")
	}

	@Test
	fun `a full inventory gathers nothing`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(
			name = "Kepo",
			inventory = (0 until capacity).map { InventorySlot(slot = it, code = "copper_ore", quantity = 1) },
		).copy(inventoryMaxItems = capacity)

		val after = GatheringService(gameApi).gatherUntilNearFull(character)

		assertTrue(requests.isEmpty(), "no harvest should fire when the bag is already full")
		assertSame(character, after)
	}

	@Test
	fun `a stacked bag counts units, not slots`() = runTest {
		val (gameApi, requests) = gameApi(bag = 100)
		val character = sampleCharacter(
			name = "Kepo",
			inventory = listOf(InventorySlot(slot = 0, code = "copper_ore", quantity = 95)),
		).copy(inventoryMaxItems = 100)

		GatheringService(gameApi).gatherUntilNearFull(character)

		assertTrue(requests.isEmpty(), "95 units in one slot is 95% of a 100-unit bag: no harvest may fire")
	}

	@Test
	fun `listed empty slots are free space, not a full bag`() = runTest {
		val (gameApi, requests) = gameApi()
		// The live API lists every slot; all-empty ones must not read as "inventory full".
		val character = sampleCharacter(
			name = "Kepo",
			inventory = (0 until capacity).map { InventorySlot(slot = it, code = "", quantity = 0) },
		).copy(inventoryMaxItems = capacity)

		val after = GatheringService(gameApi).gatherUntilNearFull(character)

		assertEquals(InventoryFill.target(character), requests.size, "one harvest per slot up to the threshold")
		assertEquals(InventoryFill.target(character), after.inventory.count { it.isOccupied })
	}
}
