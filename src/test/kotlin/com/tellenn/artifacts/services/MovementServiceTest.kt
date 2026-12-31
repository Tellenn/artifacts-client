package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.TransitionActionData
import com.tellenn.artifacts.api.model.action.UseItemActionData
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.map.MapInteraction
import com.tellenn.artifacts.api.model.map.MapTransition
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.support.FakeWorldGraph
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import com.tellenn.artifacts.world.WorldGraph
import com.tellenn.artifacts.world.WorldGraphProvider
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

class MovementServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun tile(
		x: Int,
		y: Int,
		mapId: Int,
		layer: MapLayer = MapLayer.OVERWORLD,
		access: MapAccess = MapAccess(type = MapAccessType.STANDARD),
	) = GameMap(
		mapId = mapId,
		name = "Tile",
		skin = "tiles",
		x = x,
		y = y,
		layer = layer,
		access = access,
	)

	/** A tile hosting a transition towards [to]. */
	private fun tileWithTransition(x: Int, y: Int, mapId: Int, layer: MapLayer, to: GameMap): GameMap = GameMap(
		mapId = mapId,
		name = "Entrance",
		skin = "tiles",
		x = x,
		y = y,
		layer = layer,
		access = MapAccess(type = MapAccessType.STANDARD),
		interactions = MapInteraction(
			transition = MapTransition(mapId = to.mapId, x = to.x, y = to.y, layer = to.layer),
		),
	)

	/** A world-graph provider over [tiles] whose walkable grids are [grids] (map id to grid). */
	private fun world(tiles: List<GameMap>, grids: Map<Int, Int>): WorldGraphProvider =
		FakeWorldGraph(WorldGraph(tiles, grids))

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-02T00:00:00Z",
		expiration = "2026-12-02T00:00:01Z",
	)

	/** Minimal mirror of the move request body, for asserting what the service sent. */
	@Serializable
	private data class MoveRequestProbe(
		val x: Int,
		val y: Int,
		@SerialName("map_id") val mapId: Int? = null,
	)

	/** Minimal mirror of the use request body, for asserting which potion was drunk. */
	@Serializable
	private data class UseRequestProbe(val code: String, val quantity: Int)

	/** A carried teleport consumable landing on [destinationMapId]. */
	private fun teleportPotion(code: String, destinationMapId: Int): TeleportPotion = TeleportPotion(
		item = Item(
			name = code,
			code = code,
			level = 1,
			type = "consumable",
			subtype = "potion",
			description = "Teleports to map $destinationMapId.",
			effects = listOf(
				SimpleEffect("teleport", destinationMapId, "Teleports to map ID $destinationMapId when the item is used."),
			),
			tradeable = true,
		),
		destinationMapId = destinationMapId,
	)

	/** A consumable catalog over [potions] (and no food). */
	private fun teleports(vararg potions: TeleportPotion): ConsumableCatalog = object : ConsumableCatalog {
		override suspend fun teleportPotions(): Map<String, TeleportPotion> = potions.associateBy { it.item.code }
		override suspend fun food(): Map<String, Food> = emptyMap()
	}

	/** A straight walkable corridor at y=0: map ids [firstMapId]..[firstMapId] + [length], one per x. */
	private fun corridor(length: Int, firstMapId: Int = 1): List<GameMap> =
		(0..length).map { x -> tile(x = x, y = 0, mapId = firstMapId + x) }

	/**
	 * A [GameApi] whose transport serves paginated /maps lookups, tile-by-id
	 * reads, character reads and the move/transition actions. The character's
	 * position tracks every action (starting from [liveState] when the
	 * caller's snapshot is meant to be stale — the real position differs
	 * from what the service was told), so multi-leg routes can be walked
	 * through. The move handler mirrors the game's refusal rules: a
	 * destination that is blocked answers 596, one in another walkable grid
	 * than the character's live position answers 595 ([grids], when given).
	 * Every request's method, path (with query) and body are captured.
	 */
	private fun gameApi(
		character: Character,
		pages: Map<Int, List<GameMap>> = emptyMap(),
		tilesById: Map<Int, GameMap> = emptyMap(),
		teleports: Map<String, TeleportPotion> = emptyMap(),
		liveState: Character? = null,
		grids: Map<Int, Int> = emptyMap(),
	): Pair<GameApi, MutableList<Triple<String, String, String?>>> {
		val requests = mutableListOf<Triple<String, String, String?>>()
		var state = liveState ?: character
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val query = request.url.encodedQuery
			requests += Triple(path, query, (request.body as? TextContent)?.text)

			when (path) {
				"maps" -> {
					val number = request.url.parameters["page"]?.toInt() ?: 1
					val data = pages[number] ?: error("unexpected page: $number")
					respond(
						json.encodeToString(
							DataPage.serializer(GameMap.serializer()),
							DataPage(data = data, total = pages.values.sumOf { it.size }, page = number, size = 100, pages = pages.keys.max()),
						),
					)
				}

				"maps/id/${state.mapId}" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(GameMap.serializer()),
						GameEnvelope(checkNotNull(tilesById[state.mapId], { "the mock needs tile ${state.mapId}" })),
					),
				)

				"characters/${character.name}" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Character.serializer()),
						GameEnvelope(state),
					),
				)

				"my/${character.name}/action/move" -> {
					val body = checkNotNull(requests.last().third, { "a move must carry a body" })
					val probe = json.decodeFromString(MoveRequestProbe.serializer(), body)
					val registry = pages.values.flatten() + tilesById.values
					val destination = (
						registry.firstOrNull { probe.mapId != null && it.mapId == probe.mapId }
							?: registry.firstOrNull { it.x == probe.x && it.y == probe.y && it.layer == state.layer }
							?: tile(x = probe.x, y = probe.y, mapId = probe.mapId ?: 0, layer = state.layer)
						)
					val fromGrid = grids[state.mapId]?.takeIf { it >= 0 }
					val toGrid = grids[destination.mapId]?.takeIf { it >= 0 }
					when {
						// The game's own refusal rules, mirrored: a destination
						// the character really stands on already is 490, a
						// blocked destination is 596, and a destination in
						// another walkable grid than where the character
						// really stands is 595 — a move is A*-pathed within
						// one grid.
						destination.mapId == state.mapId && destination.x == state.x && destination.y == state.y -> respond(
							"""{"error":{"code":490,"message":"The character is already at the destination."}}""",
							HttpStatusCode(490, "The character is already at the destination."),
						)

						destination.access.type == MapAccessType.BLOCKED -> respond(
							"""{"error":{"code":596,"message":"The map is blocked and cannot be accessed."}}""",
							HttpStatusCode(596, "The map is blocked and cannot be accessed."),
						)

						fromGrid != null && toGrid != null && fromGrid != toGrid -> respond(
							"""{"error":{"code":595,"message":"No path available to the destination map."}}""",
							HttpStatusCode(595, "No path available to the destination map."),
						)

						else -> {
							state = state.copy(x = destination.x, y = destination.y, mapId = destination.mapId, layer = destination.layer)
							respond(
								json.encodeToString(
									GameEnvelope.serializer(MoveActionData.serializer()),
									GameEnvelope(MoveActionData(cooldown(), destination, emptyList(), state)),
								),
							)
						}
					}
				}

				"my/${character.name}/action/transition" -> {
					val fromTile = checkNotNull(tilesById[state.mapId], { "the mock needs tile ${state.mapId}" })
					val hop = checkNotNull(fromTile.interactions.transition, { "tile must host a transition" })
					val destination = tile(x = hop.x, y = hop.y, mapId = hop.mapId, layer = hop.layer)
					state = state.copy(x = destination.x, y = destination.y, mapId = destination.mapId, layer = destination.layer)
					respond(
						json.encodeToString(
							GameEnvelope.serializer(TransitionActionData.serializer()),
							GameEnvelope(TransitionActionData(cooldown(), destination, hop, state)),
						),
					)
				}

				"my/${character.name}/action/use" -> {
					val body = checkNotNull(requests.last().third, { "a use must carry a body" })
					val probe = json.decodeFromString(UseRequestProbe.serializer(), body)
					val potion = checkNotNull(teleports[probe.code], { "the mock has no teleport potion ${probe.code}" })
					val destination = checkNotNull(
						(pages.values.flatten() + tilesById.values).firstOrNull { it.mapId == potion.destinationMapId },
						{ "the mock needs tile ${potion.destinationMapId}" },
					)
					state = state.copy(x = destination.x, y = destination.y, mapId = destination.mapId, layer = destination.layer)
					respond(
						json.encodeToString(
							GameEnvelope.serializer(UseItemActionData.serializer()),
							GameEnvelope(UseItemActionData(cooldown(), potion.item, state)),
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
	fun `moveToNearest picks the nearest same-layer tile and moves by its map id`() = runTest {
		val character = sampleCharacter(name = "Kepo", x = 5, y = 5, mapId = 1)
		val near = tile(x = 4, y = 5, mapId = 271)
		val far = tile(x = 20, y = 20, mapId = 300)
		val (gameApi, requests) = gameApi(character, pages = mapOf(1 to listOf(far, near)))

		val after = MovementService(gameApi, emptyWorld()).moveToNearest(character, MapContentType.BANK)

		assertEquals(4, after.x, "the returned character is the post-move data")
		assertEquals(5, after.y)
		assertEquals("content_type=bank&page=1&size=100", requests.single { it.first == "maps" }.second)
		val move = requests.single { it.first == "my/Kepo/action/move" }
		// A bare (x, y) would be resolved by the game against the character's
		// live layer — the stale-snapshot 596 — so the map id is always sent.
		assertEquals("""{"x":4,"y":5,"map_id":271}""", move.third, "a move always pins the destination map id")
	}

	@Test
	fun `a cross-layer destination unknown to the world graph moves by map id`() = runTest {
		val character = sampleCharacter(name = "Kepo", x = 5, y = 5, mapId = 1)
		val interiorBank = tile(x = 4, y = 5, mapId = 900, layer = MapLayer.INTERIOR)
		val (gameApi, requests) = gameApi(character, pages = mapOf(1 to listOf(interiorBank)))

		val after = MovementService(gameApi, emptyWorld()).moveToNearest(character, MapContentType.BANK)

		assertEquals(MapLayer.INTERIOR, after.layer)
		val move = requests.single { it.first == "my/Kepo/action/move" }
		assertEquals("""{"x":4,"y":5,"map_id":900}""", move.third, "cross-layer move goes by map id")
	}

	@Test
	fun `moveTo routes through the transition instead of a cross-layer move`() = runTest {
		// The live 595: Tellenn (overworld) targets an underground resource tile.
		// One move carrying map_id cannot cross the entrance, so the route must
		// be: walk to the entrance, transition, walk to the target.
		val character = sampleCharacter(name = "Tellenn", x = 4, y = 1, mapId = 334)
		val landing = tile(x = 5, y = -3, mapId = 134, layer = MapLayer.UNDERGROUND)
		val entrance = tileWithTransition(x = 5, y = -3, mapId = 133, layer = MapLayer.OVERWORLD, to = landing)
		val mine = tile(x = 5, y = -4, mapId = 83, layer = MapLayer.UNDERGROUND)
		val tiles = listOf(characterTileAt(character), entrance, landing, mine)
		val grids = mapOf(334 to 0, 133 to 0, 134 to 1, 83 to 1)
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(133 to entrance, 83 to mine),
		)

		val after = MovementService(gameApi, world(tiles, grids)).moveTo(character, mine)

		assertEquals(83, after.mapId)
		assertEquals(MapLayer.UNDERGROUND, after.layer)
		assertEquals(5, after.x)
		assertEquals(-4, after.y)
		assertEquals(
			listOf(
				"my/Tellenn/action/move",        // walk to the mine entrance
				"my/Tellenn/action/transition",  // down into the underground
				"my/Tellenn/action/move",        // walk to the mine
			),
			requests.map { it.first },
			"the route crosses the entrance instead of one cross-layer move",
		)
		val moves = requests.filter { it.first == "my/Tellenn/action/move" }
		assertEquals(
			listOf("""{"x":5,"y":-3,"map_id":133}""", """{"x":5,"y":-4,"map_id":83}"""),
			moves.map { it.third },
			"each leg pins its own same-grid destination: never one cross-grid move (that is the 595)",
		)
	}

	@Test
	fun `a move refused because the snapshot went stale re-reads the character and re-routes`() = runTest {
		// The live 596/595: the snapshot says Tellenn stands overworld next to
		// the copper, while he was played manually into the mine (map 83,
		// underground grid 1) — the position the game actually moves him from.
		// The same-grid walk is refused (595 from the real position), the
		// character is re-read live, and the route goes through the mine
		// stairs. The blocked underground tile at the same (2,0) coordinates
		// mirrors the live world: a bare move — resolved against the live
		// layer — would land on it and earn the 596.
		val snapshot = sampleCharacter(name = "Tellenn", x = 2, y = 1, mapId = 5)
		val live = sampleCharacter(name = "Tellenn", x = 5, y = -4, mapId = 83, layer = MapLayer.UNDERGROUND)
		val copper = tile(x = 2, y = 0, mapId = 277)
		val blockedBelow = tile(
			x = 2, y = 0, mapId = 278, layer = MapLayer.UNDERGROUND,
			access = MapAccess(type = MapAccessType.BLOCKED),
		)
		val mine = tile(x = 5, y = -4, mapId = 83, layer = MapLayer.UNDERGROUND)
		val stairsBelow = tileWithTransition(
			x = 5, y = -3, mapId = 134, layer = MapLayer.UNDERGROUND,
			to = tile(x = 5, y = -3, mapId = 133),
		)
		val stairsAbove = tileWithTransition(
			x = 5, y = -3, mapId = 133, layer = MapLayer.OVERWORLD,
			to = tile(x = 5, y = -3, mapId = 134, layer = MapLayer.UNDERGROUND),
		)
		val tiles = listOf(characterTileAt(snapshot), copper, blockedBelow, mine, stairsBelow, stairsAbove)
		val grids = mapOf(5 to 0, 277 to 0, 278 to -1, 83 to 1, 134 to 1, 133 to 0)
		val (gameApi, requests) = gameApi(
			snapshot,
			tilesById = mapOf(277 to copper, 278 to blockedBelow, 134 to stairsBelow, 133 to stairsAbove),
			liveState = live,
			grids = grids,
		)

		val after = MovementService(gameApi, world(tiles, grids)).moveTo(snapshot, copper)

		assertEquals(277, after.mapId)
		assertEquals(2, after.x)
		assertEquals(0, after.y)
		assertEquals(MapLayer.OVERWORLD, after.layer)
		assertEquals(
			listOf(
				"my/Tellenn/action/move",        // the planned same-grid walk, refused from the real position
				"characters/Tellenn",            // the live re-read the refusal earns
				"my/Tellenn/action/move",        // walk to the mine stairs
				"my/Tellenn/action/transition",  // up into the overworld
				"my/Tellenn/action/move",        // walk to the copper
			),
			requests.map { it.first },
			"the drift is recovered by re-planning from the live position, through the stairs",
		)
		assertEquals("""{"x":2,"y":0,"map_id":277}""", requests[0].third, "the refused move still pinned its destination")
		assertTrue(
			requests.filter { it.first == "my/Tellenn/action/move" }.all { it.third!!.contains("map_id") },
			"every move pins its destination map id: a bare (x, y) would resolve on the live layer — the 596",
		)
	}

	@Test
	fun `a refusal from a position that did not drift fails loudly after one re-read`() = runTest {
		// A genuinely blocked destination (the world graph is stale, the tile
		// closed): the 596 is the game's truthful answer, not a drift — the
		// fresh snapshot says the same position, so the original refusal
		// surfaces instead of a doomed re-plan.
		val character = sampleCharacter(name = "Tellenn", x = 2, y = 1, mapId = 5)
		val blocked = tile(
			x = 2, y = 0, mapId = 278, layer = MapLayer.UNDERGROUND,
			access = MapAccess(type = MapAccessType.BLOCKED),
		)
		val (gameApi, requests) = gameApi(character, tilesById = mapOf(278 to blocked))

		val failure = assertFailsWith<GameApiException> {
			MovementService(gameApi, emptyWorld()).moveTo(character, blocked)
		}

		assertEquals(596, failure.statusCode)
		assertEquals(
			listOf("my/Tellenn/action/move", "characters/Tellenn"),
			requests.map { it.first },
			"the move is refused, the character re-read once — no second attempt from the same position",
		)
	}

	@Test
	fun `a move refused because the character already stands at the destination returns the live position`() = runTest {
		// The live 490: the snapshot says Cloud still stands on the task
		// monster's tile while he was really parked at the bank (manual
		// play, another lane's gear trip) — the very move the pass re-issues
		// is answered with "already at the destination", the game's own
		// position report. The live re-read proves the drift and repairs
		// the store; the move ends on the live state, no second attempt.
		val snapshot = sampleCharacter(name = "Cloud", x = 2, y = 0, mapId = 277)
		val bank = tile(x = 4, y = 1, mapId = 334)
		val live = sampleCharacter(name = "Cloud", x = 4, y = 1, mapId = 334)
		val (gameApi, requests) = gameApi(snapshot, tilesById = mapOf(334 to bank), liveState = live)

		val after = MovementService(gameApi, emptyWorld()).moveTo(snapshot, bank)

		assertEquals(334, after.mapId)
		assertEquals(4, after.x)
		assertEquals(1, after.y)
		assertEquals(
			listOf("my/Cloud/action/move", "characters/Cloud"),
			requests.map { it.first },
			"the refused move earns one live re-read and no second move — the game just said where Cloud stands",
		)
		assertEquals("""{"x":4,"y":1,"map_id":334}""", requests[0].third, "the refused move still pinned its destination")
	}

	@Test
	fun `moveTo is a no-op when already parked on the tile`() = runTest {
		val character = sampleCharacter(name = "Kepo", x = 4, y = 5, mapId = 271)
		val here = tile(x = 4, y = 5, mapId = 271)
		val (gameApi, requests) = gameApi(character, pages = mapOf(1 to listOf(here)))

		val after = MovementService(gameApi, emptyWorld()).moveTo(character, here)

		assertEquals(character, after, "no move: the snapshot is returned untouched")
		assertTrue(requests.isEmpty(), "no API call should happen")
	}

	@Test
	fun `a world without tiles of the content type fails loudly`() = runTest {
		val character = sampleCharacter(name = "Kepo")
		val (gameApi, _) = gameApi(character, pages = mapOf(1 to emptyList()))

		val failure = assertFailsWith<IllegalStateException> {
			MovementService(gameApi, emptyWorld()).moveToNearest(character, MapContentType.BANK)
		}
		assertEquals("The world exposes no tiles (content_type=bank); cannot move.", failure.message)
	}

	@Test
	fun `a content code with no tiles in the world fails with the typed no-tiles failure`() = runTest {
		// The production shape: an event-only resource whose window closed —
		// zero tiles in the world — must surface its own typed failure so the
		// caller can defer the work instead of failing its whole pass.
		val character = sampleCharacter(name = "Tellenn")
		val (gameApi, requests) = gameApi(character, pages = mapOf(1 to emptyList()))

		val failure = assertFailsWith<NoContentTilesException> {
			MovementService(gameApi, emptyWorld()).nearestTile(character, contentCode = "strange_rocks")
		}

		assertEquals("The world exposes no tiles (content_code=strange_rocks); cannot move.", failure.message)
		assertEquals("strange_rocks", failure.contentCode)
		assertEquals(1, requests.count { it.first == "maps" }, "the whole world is still searched before failing")
	}

	@Test
	fun `nearest tile is searched across every page`() = runTest {
		val character = sampleCharacter(name = "Kepo", x = 5, y = 5, mapId = 1)
		val nearOnPage2 = tile(x = 6, y = 5, mapId = 272)
		val farOnPage1 = tile(x = 20, y = 20, mapId = 300)
		val (gameApi, requests) = gameApi(
			character,
			pages = mapOf(1 to listOf(farOnPage1), 2 to listOf(nearOnPage2)),
		)

		val after = MovementService(gameApi, emptyWorld()).moveToNearest(character, MapContentType.BANK)

		assertEquals(6, after.x, "the nearest tile on page 2 wins over the far one on page 1")
		assertEquals(2, requests.count { it.first == "maps" }, "both pages are fetched")
	}

	@Test
	fun `a content code alone moves to the nearest tile hosting it`() = runTest {
		val character = sampleCharacter(name = "Cloud", x = 0, y = 0, mapId = 1)
		val chicken = tile(x = 1, y = 0, mapId = 400)
		val farChicken = tile(x = 20, y = 20, mapId = 401)
		val (gameApi, requests) = gameApi(character, pages = mapOf(1 to listOf(farChicken, chicken)))

		val after = MovementService(gameApi, emptyWorld()).moveToNearest(character, "chicken")

		assertEquals(1, after.x, "the nearest chicken wins")
		assertEquals(
			"content_code=chicken&page=1&size=100",
			requests.single { it.first == "maps" }.second,
			"no content_type is sent when only a code is given",
		)
		val move = requests.single { it.first == "my/Cloud/action/move" }
		assertEquals("""{"x":1,"y":0,"map_id":400}""", move.third)
	}

	@Test
	fun `a content code is passed through as content_code`() = runTest {
		val character = sampleCharacter(name = "Cloud", x = 0, y = 0, mapId = 1)
		val chicken = tile(x = 1, y = 0, mapId = 400)
		val (gameApi, requests) = gameApi(character, pages = mapOf(1 to listOf(chicken)))

		MovementService(gameApi, emptyWorld()).moveToNearest(character, MapContentType.MONSTER, contentCode = "chicken")

		assertEquals(
			"content_type=monster&content_code=chicken&page=1&size=100",
			requests.single { it.first == "maps" }.second,
		)
	}

	@Test
	fun `a bare nearest-tile lookup without any filter is refused`() = runTest {
		val character = sampleCharacter(name = "Kepo")
		val (gameApi, requests) = gameApi(character, pages = mapOf(1 to emptyList()))

		val failure = assertFailsWith<IllegalStateException> {
			MovementService(gameApi, emptyWorld()).nearestTile(character)
		}
		assertTrue(
			failure.message!!.startsWith("A tile lookup needs a content type and/or a content code"),
			"the precondition must fire before any API call",
		)
		assertTrue(requests.isEmpty())
	}

	@Test
	fun `transition goes through the tile's transition and returns the new position`() = runTest {
		val character = sampleCharacter(name = "Tellenn", x = 3, y = 4, mapId = 1)
		val underground = tile(x = 10, y = 10, mapId = 555, layer = MapLayer.UNDERGROUND)
		val entrance = tileWithTransition(x = 3, y = 4, mapId = 1, layer = MapLayer.OVERWORLD, to = underground)
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(1 to entrance),
		)

		val after = MovementService(gameApi, emptyWorld()).transition(character)

		assertEquals(555, after.mapId)
		assertEquals(MapLayer.UNDERGROUND, after.layer)
		assertEquals(10, after.x)
		assertEquals(10, after.y)
		assertEquals(
			listOf("maps/id/1", "my/Tellenn/action/transition"),
			requests.map { it.first },
			"the tile is inspected first, then the transition action fires",
		)
	}

	@Test
	fun `transition on a tile without a transition fails before any action`() = runTest {
		val character = sampleCharacter(name = "Tellenn", x = 3, y = 4, mapId = 1)
		val plainTile = tile(x = 3, y = 4, mapId = 1)
		val (gameApi, requests) = gameApi(character, tilesById = mapOf(1 to plainTile))

		val failure = assertFailsWith<IllegalStateException> {
			MovementService(gameApi, emptyWorld()).transition(character)
		}
		assertEquals(
			"The tile \"Tile\" (OVERWORLD 3,4) hosts no transition.",
			failure.message,
		)
		assertEquals(listOf("maps/id/1"), requests.map { it.first }, "no action should be attempted")
	}

	@Test
	fun `travelTo never plans through a same-layer transition into the wrong grid`() = runTest {
		// Two houses on the interior layer: the target sits in house A. The
		// door to house B is nearer, but lands in a different walkable grid —
		// a layer-based planner would route through it and hit 595 at runtime.
		val character = sampleCharacter(name = "Kepo", x = 0, y = 0, mapId = 1)
		val houseAInside = tile(x = 11, y = 10, mapId = 100, layer = MapLayer.INTERIOR)
		val houseATarget = tile(x = 12, y = 10, mapId = 500, layer = MapLayer.INTERIOR)
		val doorA = tileWithTransition(x = 5, y = 0, mapId = 3, layer = MapLayer.OVERWORLD, to = houseAInside)
		val houseBInside = tile(x = 30, y = 30, mapId = 200, layer = MapLayer.INTERIOR)
		val doorB = tileWithTransition(x = 1, y = 0, mapId = 2, layer = MapLayer.OVERWORLD, to = houseBInside)
		val tiles = listOf(characterTileAt(character), doorA, doorB, houseAInside, houseATarget, houseBInside)
		val grids = mapOf(1 to 0, 3 to 0, 2 to 0, 100 to 1, 500 to 1, 200 to 2)
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(3 to doorA, 500 to houseATarget),
		)

		val after = MovementService(gameApi, world(tiles, grids)).travelTo(character, houseATarget)

		assertEquals(500, after.mapId)
		assertEquals(12, after.x)
		assertEquals(
			listOf(
				"my/Kepo/action/move",        // walk to door A — the far door, because grids rule
				"my/Kepo/action/transition",   // into house A
				"my/Kepo/action/move",        // walk to the target inside house A
			),
			requests.map { it.first },
			"door B (nearer, wrong grid) must never be used",
		)
		assertEquals(
			5,
			json.decodeFromString<MoveRequestProbe>(requests.first().third!!).x,
			"the walk targets door A (x=5), never the nearer door B (x=1)",
		)
	}

	@Test
	fun `travelTo crosses grids through steps, transitions and steps again`() = runTest {
		val character = sampleCharacter(name = "Tellenn", x = 0, y = 0, mapId = 1)
		val d1 = tile(x = 11, y = 10, mapId = 100, layer = MapLayer.INTERIOR)
		val entrance = tileWithTransition(x = 1, y = 0, mapId = 2, layer = MapLayer.OVERWORLD, to = d1)
		val d2 = tile(x = 4, y = 5, mapId = 601, layer = MapLayer.UNDERGROUND)
		val stairs = tileWithTransition(x = 10, y = 10, mapId = 101, layer = MapLayer.INTERIOR, to = d2)
		val d3 = tile(x = 30, y = 30, mapId = 200, layer = MapLayer.INTERIOR)
		val decoyDoor = tileWithTransition(x = 9, y = 9, mapId = 3, layer = MapLayer.OVERWORLD, to = d3)
		val target = tile(x = 5, y = 5, mapId = 600, layer = MapLayer.UNDERGROUND)
		val tiles = listOf(
			characterTileAt(character), entrance, stairs, decoyDoor, d1, d2, d3, target,
		)
		val grids = mapOf(1 to 0, 2 to 0, 3 to 0, 100 to 1, 101 to 1, 200 to 2, 601 to 3, 600 to 3)
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(2 to entrance, 101 to stairs, 600 to target),
		)

		val after = MovementService(gameApi, world(tiles, grids)).travelTo(character, target)

		assertEquals(600, after.mapId)
		assertEquals(MapLayer.UNDERGROUND, after.layer)
		assertEquals(5, after.x)
		assertEquals(5, after.y)
		assertEquals(
			listOf(
				"my/Tellenn/action/move",        // walk to the entrance (nearest overworld door, not the decoy)
				"my/Tellenn/action/transition",  // into the interior
				"my/Tellenn/action/move",        // walk to the stairs
				"my/Tellenn/action/transition",  // into the underground
				"my/Tellenn/action/move",        // walk to the target
			),
			requests.map { it.first },
			"the route must be: walk, transition, walk, transition, walk",
		)
		assertEquals("""{"x":1,"y":0,"map_id":2}""", requests[0].third, "first step walks to the nearest entrance")
	}

	@Test
	fun `travelTo within one grid is a single walk without any transition`() = runTest {
		val character = sampleCharacter(name = "Kepo", x = 0, y = 0, mapId = 1)
		val target = tile(x = 4, y = 5, mapId = 271)
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(271 to target),
		)

		val after = MovementService(
			gameApi,
			world(listOf(characterTileAt(character), target), mapOf(1 to 0, 271 to 0)),
		).travelTo(character, target)

		assertEquals(271, after.mapId)
		assertEquals(
			listOf("my/Kepo/action/move"),
			requests.map { it.first },
			"same-grid travel needs no transitions",
		)
		assertEquals("""{"x":4,"y":5,"map_id":271}""", requests.single().third)
	}

	@Test
	fun `travelTo to the current tile makes no API call`() = runTest {
		val character = sampleCharacter(name = "Kepo", x = 4, y = 5, mapId = 271)
		val here = tile(x = 4, y = 5, mapId = 271)
		val (gameApi, requests) = gameApi(character, tilesById = mapOf(271 to here))

		val after = MovementService(gameApi, world(listOf(here), mapOf(271 to 0))).travelTo(character, here)

		assertEquals(character, after, "already there: the snapshot is returned untouched")
		assertTrue(requests.isEmpty(), "no API call should happen")
	}

	@Test
	fun `travelTo to an unreachable grid fails loudly before any action`() = runTest {
		val character = sampleCharacter(name = "Tellenn", x = 0, y = 0, mapId = 1)
		val d3 = tile(x = 30, y = 30, mapId = 200, layer = MapLayer.INTERIOR)
		val door = tileWithTransition(x = 1, y = 0, mapId = 2, layer = MapLayer.OVERWORLD, to = d3)
		val target = tile(x = 5, y = 5, mapId = 600, layer = MapLayer.UNDERGROUND)
		val tiles = listOf(characterTileAt(character), door, d3, target)
		val grids = mapOf(1 to 0, 2 to 0, 200 to 1, 600 to 2)
		val (gameApi, requests) = gameApi(character)

		val failure = assertFailsWith<IllegalStateException> {
			MovementService(gameApi, world(tiles, grids)).travelTo(character, target)
		}
		assertTrue(
			failure.message!!.startsWith("No route from map 1 (0,0, grid 0) to map 600 (5,5, grid 2)"),
			"the failure must name both ends and their grids: ${failure.message}",
		)
		assertTrue(requests.isEmpty(), "no character action should be attempted on a dead plan")
	}

	@Test
	fun `travelTo to a tile outside the world graph fails loudly`() = runTest {
		val character = sampleCharacter(name = "Kepo", x = 0, y = 0, mapId = 1)
		val target = tile(x = 5, y = 5, mapId = 999)
		val (gameApi, requests) = gameApi(character)

		val failure = assertFailsWith<IllegalStateException> {
			MovementService(gameApi, world(listOf(characterTileAt(character)), mapOf(1 to 0))).travelTo(character, target)
		}
		assertTrue(
			failure.message!!.startsWith("Cannot plan to map 999 (5,5)"),
			"the failure must say the target is unknown/blocked: ${failure.message}",
		)
		assertTrue(requests.isEmpty())
	}

	@Test
	fun `travelTo walks the whole grid chain and planGridRoute names the intermediate grids`() = runTest {
		// Four grids chained a -> b -> c -> d; the target lives in d.
		val character = sampleCharacter(name = "Renoir", x = 0, y = 0, mapId = 1)
		val bInside = tile(x = 1, y = 0, mapId = 100, layer = MapLayer.INTERIOR)
		val doorAB = tileWithTransition(x = 0, y = 5, mapId = 2, layer = MapLayer.OVERWORLD, to = bInside)
		val cInside = tile(x = 2, y = 0, mapId = 300, layer = MapLayer.UNDERGROUND)
		val hatchBC = tileWithTransition(x = 2, y = 5, mapId = 101, layer = MapLayer.INTERIOR, to = cInside)
		val dInside = tile(x = 3, y = 0, mapId = 400, layer = MapLayer.UNDERGROUND)
		val portalCD = tileWithTransition(x = 4, y = 5, mapId = 301, layer = MapLayer.UNDERGROUND, to = dInside)
		val target = tile(x = 6, y = 6, mapId = 401, layer = MapLayer.UNDERGROUND)
		val tiles = listOf(
			characterTileAt(character), doorAB, bInside, hatchBC, cInside, portalCD, dInside, target,
		)
		val grids = mapOf(1 to 0, 2 to 0, 100 to 1, 101 to 1, 300 to 2, 301 to 2, 400 to 3, 401 to 3)
		val graph = world(tiles, grids)
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(2 to doorAB, 101 to hatchBC, 301 to portalCD, 401 to target),
		)

		val movement = MovementService(gameApi, graph)
		assertEquals(listOf(0, 1, 2, 3), movement.planGridRoute(character, target), "a to d goes through b and c")

		val after = movement.travelTo(character, target)

		assertEquals(401, after.mapId)
		assertEquals(6, after.x)
		assertEquals(6, after.y)
		assertEquals(
			listOf(
				"my/Renoir/action/move",        // a: walk to the door
				"my/Renoir/action/transition",  // into b
				"my/Renoir/action/move",        // b: walk to the hatch
				"my/Renoir/action/transition",  // into c
				"my/Renoir/action/move",        // c: walk to the portal
				"my/Renoir/action/transition",  // into d
				"my/Renoir/action/move",        // d: walk to the target
			),
			requests.map { it.first },
			"every grid hop is walked to its entrance, then transitioned",
		)
	}

	@Test
	fun `a long walk drinks the teleport potion that lands closer to the target`() = runTest {
		val potion = teleportPotion("recall_potion", destinationMapId = 29)
		val character = sampleCharacter(
			name = "Kepo", x = 0, y = 0, mapId = 1,
			inventory = listOf(InventorySlot(slot = 0, code = "recall_potion", quantity = 1)),
		)
		val corridor = corridor(30)
		val target = corridor[30]
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(29 to corridor[28], 31 to target),
			teleports = mapOf("recall_potion" to potion),
		)

		val after = MovementService(gameApi, world(corridor, corridor.associate { it.mapId to 0 }), teleports(potion))
			.moveTo(character, target)

		assertEquals(31, after.mapId)
		assertEquals(30, after.x)
		assertEquals(
			listOf("my/Kepo/action/use", "my/Kepo/action/move"),
			requests.map { it.first },
			"the potion is drunk first, then the short remaining walk",
		)
		assertEquals("""{"code":"recall_potion","quantity":1}""", requests[0].third)
	}

	@Test
	fun `a short walk does not drink a potion`() = runTest {
		val potion = teleportPotion("recall_potion", destinationMapId = 1)
		val character = sampleCharacter(
			name = "Kepo", x = 28, y = 0, mapId = 29,
			inventory = listOf(InventorySlot(slot = 0, code = "recall_potion", quantity = 1)),
		)
		val corridor = corridor(30)
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(31 to corridor[30]),
			teleports = mapOf("recall_potion" to potion),
		)

		MovementService(gameApi, world(corridor, corridor.associate { it.mapId to 0 }), teleports(potion))
			.moveTo(character, corridor[30])

		assertEquals(listOf("my/Kepo/action/move"), requests.map { it.first }, "two cells are worth more than a potion")
	}

	@Test
	fun `the cheapest teleport potion wins`() = runTest {
		val far = teleportPotion("far_potion", destinationMapId = 11)
		val near = teleportPotion("near_potion", destinationMapId = 29)
		val character = sampleCharacter(
			name = "Kepo", x = 0, y = 0, mapId = 1,
			inventory = listOf(
				InventorySlot(slot = 0, code = "far_potion", quantity = 1),
				InventorySlot(slot = 1, code = "near_potion", quantity = 1),
			),
		)
		val corridor = corridor(30)
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(11 to corridor[10], 29 to corridor[28], 31 to corridor[30]),
			teleports = mapOf("far_potion" to far, "near_potion" to near),
		)

		MovementService(gameApi, world(corridor, corridor.associate { it.mapId to 0 }), teleports(far, near))
			.moveTo(character, corridor[30])

		assertEquals(
			"""{"code":"near_potion","quantity":1}""",
			requests.single { it.first == "my/Kepo/action/use" }.third,
			"the potion landing closest to the target wins",
		)
	}

	@Test
	fun `a teleport is taken when the target is unreachable on foot`() = runTest {
		val potion = teleportPotion("recall_potion", destinationMapId = 100)
		val character = sampleCharacter(
			name = "Kepo", x = 0, y = 0, mapId = 1,
			inventory = listOf(InventorySlot(slot = 0, code = "recall_potion", quantity = 1)),
		)
		val home = corridor(5)
		val island = listOf(tile(x = 20, y = 0, mapId = 100), tile(x = 21, y = 0, mapId = 101))
		val target = island[1]
		val tiles = home + island
		val grids = home.associate { it.mapId to 0 } + island.associate { it.mapId to 1 }
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(100 to island[0], 101 to target),
			teleports = mapOf("recall_potion" to potion),
		)

		val after = MovementService(gameApi, world(tiles, grids), teleports(potion)).travelTo(character, target)

		assertEquals(101, after.mapId)
		assertEquals(
			listOf("my/Kepo/action/use", "my/Kepo/action/move"),
			requests.map { it.first },
			"an unreachable target is reached through the potion",
		)
	}

	@Test
	fun `an equipped utility potion is not travel stock`() = runTest {
		val potion = teleportPotion("recall_potion", destinationMapId = 29)
		val character = sampleCharacter(name = "Kepo", x = 0, y = 0, mapId = 1).copy(
			utility1Slot = "recall_potion",
			utility1SlotQuantity = 5,
		)
		val corridor = corridor(30)
		val (gameApi, requests) = gameApi(
			character,
			tilesById = mapOf(29 to corridor[28], 31 to corridor[30]),
			teleports = mapOf("recall_potion" to potion),
		)

		MovementService(gameApi, world(corridor, corridor.associate { it.mapId to 0 }), teleports(potion))
			.moveTo(character, corridor[30])

		assertEquals(listOf("my/Kepo/action/move"), requests.map { it.first }, "only the inventory is travel stock")
	}

	/** The character's own position as a tile, for world-graph fixtures. */
	private fun characterTileAt(character: Character) =
		tile(x = character.x, y = character.y, mapId = character.mapId, layer = character.layer)
}
