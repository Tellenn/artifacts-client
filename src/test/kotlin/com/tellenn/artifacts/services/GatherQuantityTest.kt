package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.SkillActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.Condition
import com.tellenn.artifacts.api.model.shared.ConditionOperator
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.Drop
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SkillDetails
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The gather-N × item pass (#8 follow-up): harvest a quota of one item,
 * emptying the bag at the nearest available bank whenever it fills up and
 * walking back to the resource to continue.
 */
class GatherQuantityTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val capacity = 2

	private val resource = tile(x = 2, y = 0, mapId = 2, name = "Copper vein", skin = "copper")

	/** Costs 100 gold to enter. */
	private val costlyBank = tile(
		x = 0,
		y = 1,
		mapId = 271,
		name = "Vault bank",
		skin = "bank",
		access = MapAccess(
			type = MapAccessType.CONDITIONAL,
			conditions = listOf(Condition(code = "gold", operator = ConditionOperator.COST, value = 100)),
		),
	)

	/** Free, but farther. */
	private val freeBank = tile(x = 9, y = 1, mapId = 272, name = "City bank", skin = "bank")

	/** A character parked away from the resource with an empty 2-slot bag. */
	private fun character(gold: Int = 0) =
		sampleCharacter(name = "Kepo", gold = gold).copy(inventoryMaxItems = capacity)

	private fun production(gameApi: GameApi) = ProductionService(
		MovementService(gameApi, emptyWorld()),
		GatheringService(gameApi),
		BankService(gameApi, PassthroughBankState(gameApi)),
		BankErrand(MovementService(gameApi, emptyWorld()), BankService(gameApi, PassthroughBankState(gameApi))),
		CraftService(gameApi),
		RecyclingService(gameApi),
	)

	/**
	 * A [GameApi] scripting the gather loop: the resource drop fills one slot
	 * per harvest, banks serve the /maps lookup, moves track the character's
	 * position (and refuse a bank when [refuseBank] names it with a 496), and
	 * deposits empty the bag. Every request's path and body are captured.
	 */
	private fun gameApi(
		banks: List<GameMap> = listOf(costlyBank, freeBank),
		drop: String = "copper_ore",
		refuseBank: GameMap? = null,
	): Pair<GameApi, MutableList<Pair<String, String?>>> {
		val requests = mutableListOf<Pair<String, String?>>()
		var carried: List<InventorySlot> = emptyList()
		var position = resource
		var harvests = 0
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when (path) {
				"my/Kepo/action/gathering" -> {
					harvests++
					carried = carried + InventorySlot(slot = carried.size, code = drop, quantity = 1)
					respond(
						json.encodeToString(
							GameEnvelope.serializer(SkillActionData.serializer()),
							GameEnvelope(
								SkillActionData(
									cooldown = cooldown(),
									details = SkillDetails(xp = 1, items = listOf(Drop(code = drop, quantity = 1))),
									character = at(position, carried),
								),
							),
						),
					)
				}

				"my/Kepo/action/move" -> {
					val target = json.decodeFromString(MoveRequestProbe.serializer(), body!!)
					val tile = (banks + resource).first { it.x == target.x && it.y == target.y }
					if (tile == refuseBank) {
						respond(
							"""{"error":{"code":496,"message":"Conditions not met."}}""",
							HttpStatusCode(496, "Conditions not met"),
						)
					} else {
						position = tile
						respond(
							json.encodeToString(
								GameEnvelope.serializer(MoveActionData.serializer()),
								GameEnvelope(
									MoveActionData(
										cooldown = cooldown(),
										destination = tile,
										path = emptyList(),
										character = at(tile, carried),
									),
								),
							),
						)
					}
				}

				"maps" -> respond(
					json.encodeToString(
						DataPage.serializer(GameMap.serializer()),
						DataPage(data = banks, total = banks.size, page = 1, size = 100, pages = 1),
					),
				)

				"my/Kepo/action/bank/deposit/item" -> {
					carried = emptyList()
					respond(
						json.encodeToString(
							GameEnvelope.serializer(BankItemActionData.serializer()),
							GameEnvelope(
								BankItemActionData(
									cooldown = cooldown(),
									items = emptyList(),
									bank = emptyList(),
									character = at(position, carried),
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
	fun `banks at the nearest available bank when full and keeps gathering after returning`() = runTest {
		val (gameApi, requests) = gameApi()
		val production = production(gameApi)

		val after = production.gather(character(), resource, "copper_ore", quantity = 5)

		assertEquals(
			listOf(
				// walk to the resource
				"my/Kepo/action/move",
				// the 2-slot bag hits its unload threshold (80% → 1 slot)
				"my/Kepo/action/gathering",
				// the near bank costs 100 gold (we hold none): bank at the far, free one
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
				// back to the resource, one more unit per bag
				"my/Kepo/action/move",
				"my/Kepo/action/gathering",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
				"my/Kepo/action/move",
				"my/Kepo/action/gathering",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
				"my/Kepo/action/move",
				"my/Kepo/action/gathering",
				"maps",
				"my/Kepo/action/move",
				"my/Kepo/action/bank/deposit/item",
				"my/Kepo/action/move",
				// the last unit reaches the quota
				"my/Kepo/action/gathering",
			),
			requests.map { it.first },
			"gather, bank at the threshold, return, repeat until the quota",
		)
		assertEquals(
			listOf(
				"""{"x":2,"y":0,"map_id":2}""",
				"""{"x":9,"y":1,"map_id":272}""",
				"""{"x":2,"y":0,"map_id":2}""",
				"""{"x":9,"y":1,"map_id":272}""",
				"""{"x":2,"y":0,"map_id":2}""",
				"""{"x":9,"y":1,"map_id":272}""",
				"""{"x":2,"y":0,"map_id":2}""",
				"""{"x":9,"y":1,"map_id":272}""",
				"""{"x":2,"y":0,"map_id":2}""",
			),
			requests.filter { it.first == "my/Kepo/action/move" }.map { it.second },
			"the costly near bank is never walked to; every bank trip goes to the free far one",
		)
		assertEquals(
			listOf(
				"""[{"code":"copper_ore","quantity":1}]""",
				"""[{"code":"copper_ore","quantity":1}]""",
				"""[{"code":"copper_ore","quantity":1}]""",
				"""[{"code":"copper_ore","quantity":1}]""",
			),
			requests.filter { it.first == "my/Kepo/action/bank/deposit/item" }.map { it.second },
			"each bag is banked whole (one entry per stack-slot, as the game drops them)",
		)
		assertEquals(1, after.inventory.count { it.isOccupied }, "the tail of the run stays in the bag")
	}

	@Test
	fun `a bank the game refuses with 496 is skipped for the next one, and gold is kept`() = runTest {
		// Standard access on paper, so the snapshot pre-check passes and only
		// the game's own answer can turn the near bank away.
		val nearBank = costlyBank.copy(access = MapAccess(type = MapAccessType.STANDARD))
		val (gameApi, requests) = gameApi(banks = listOf(nearBank, freeBank), refuseBank = nearBank)
		val production = production(gameApi)

		production.gather(character(gold = 50), resource, "copper_ore", quantity = 3)

		val moves = requests.filter { it.first == "my/Kepo/action/move" }.map { it.second }
		assertEquals(
			listOf(
				"""{"x":2,"y":0,"map_id":2}""",
				"""{"x":0,"y":1,"map_id":271}""",
				"""{"x":9,"y":1,"map_id":272}""",
				"""{"x":2,"y":0,"map_id":2}""",
				"""{"x":0,"y":1,"map_id":271}""",
				"""{"x":9,"y":1,"map_id":272}""",
				"""{"x":2,"y":0,"map_id":2}""",
			),
			moves,
			"the refused near bank is retried on the next candidate, not walked through",
		)
		assertTrue(
			requests.none { it.first.endsWith("deposit/gold") },
			"banking for a gather trip must not deposit gold: a bank's access may cost it",
		)
	}

	@Test
	fun `a full bag without the target fails loudly instead of banking forever`() = runTest {
		val (gameApi, requests) = gameApi(drop = "wood")
		val production = production(gameApi)

		val failure = assertFailsWith<IllegalStateException> {
			production.gather(character(), resource, "copper_ore", quantity = 5)
		}

		assertTrue("does not yield" in failure.message!!, "the wrong tile must be named: ${failure.message}")
		assertEquals(
			listOf(
				"my/Kepo/action/move",
				"my/Kepo/action/gathering",
			),
			requests.map { it.first },
			"one bag's worth (the 80% threshold) is enough to give up: no bank trip fires",
		)
	}

	// --- fixtures ---

	private fun tile(
		x: Int,
		y: Int,
		mapId: Int,
		name: String,
		skin: String,
		access: MapAccess = MapAccess(type = MapAccessType.STANDARD),
	) = GameMap(
		mapId = mapId,
		name = name,
		skin = skin,
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = access,
	)

	/** Places the character on [tile] with [inventory] and the test's 2-slot bag. */
	private fun at(tile: GameMap, inventory: List<InventorySlot>) =
		sampleCharacter(name = "Kepo", x = tile.x, y = tile.y, mapId = tile.mapId, inventory = inventory)
			.copy(inventoryMaxItems = capacity)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-02T00:00:00Z",
		expiration = "2026-12-02T00:00:01Z",
	)

	/** Minimal mirror of the move request body, for resolving the target tile. */
	@Serializable
	private data class MoveRequestProbe(
		val x: Int,
		val y: Int,
		@SerialName("map_id") val mapId: Int? = null,
	)
}
