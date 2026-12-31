package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.action.RestActionData
import com.tellenn.artifacts.api.model.action.UseItemActionData
import com.tellenn.artifacts.api.model.action.ItemActionRequest
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.combat.CharacterFight
import com.tellenn.artifacts.api.model.combat.CharacterMultiFightResult
import com.tellenn.artifacts.api.model.combat.FightActionData
import com.tellenn.artifacts.api.model.combat.FightResult
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.Condition
import com.tellenn.artifacts.api.model.shared.ConditionOperator
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleEffect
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
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CombatServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun item(code: String, heal: Int, conditions: List<Condition> = emptyList()) = Item(
		name = code,
		code = code,
		level = 1,
		type = "consumable",
		subtype = "food",
		description = "A food.",
		conditions = conditions,
		effects = listOf(SimpleEffect("heal", heal, "Restores $heal HP.")),
		tradeable = true,
	)

	/** An in-memory catalog over [items]: heal effects become food. */
	private fun catalog(vararg items: Item): ConsumableCatalog = object : ConsumableCatalog {
		override suspend fun teleportPotions(): Map<String, TeleportPotion> = emptyMap()
		override suspend fun food(): Map<String, Food> =
			items.mapNotNull { item ->
				val heal = item.effects.firstOrNull { it.code == "heal" }?.value ?: return@mapNotNull null
				item.code to Food(item, heal)
			}.toMap()
	}

	private fun inventory(vararg stacks: Pair<String, Int>): List<InventorySlot> =
		stacks.mapIndexed { index, (code, quantity) -> InventorySlot(slot = index, code = code, quantity = quantity) }

	private fun Character.holding(): Map<String, Int> =
		inventory.filter { it.isOccupied }
			.groupBy({ it.code }, { it.quantity })
			.mapValues { (_, quantities) -> quantities.sum() }

	private fun Character.withHolding(held: Map<String, Int>): Character = copy(
		inventory = held.entries.filter { it.value > 0 }
			.mapIndexed { index, (code, quantity) -> InventorySlot(slot = index, code = code, quantity = quantity) },
	)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-03T00:00:00Z",
		expiration = "2026-12-03T00:00:01Z",
	)

	private inline fun <reified T> envelope(serializer: kotlinx.serialization.KSerializer<T>, value: T) =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	/**
	 * A [CombatService] over a scripted transport: a use removes one unit and
	 * heals by the catalog's value (clamped at max HP), a rest heals to full.
	 * Captures each request's path and body.
	 */
	private suspend fun script(
		character: Character,
		catalog: ConsumableCatalog,
		refused: Set<String> = emptySet(),
	): Pair<CombatService, MutableList<Pair<String, String?>>> {
		val food = catalog.food()
		val requests = mutableListOf<Pair<String, String?>>()
		var state = character
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val body = (request.body as? TextContent)?.text
			requests += path to body
			when (path) {
				"my/${character.name}/action/use" -> {
					val use = json.decodeFromString(ItemActionRequest.serializer(), checkNotNull(body))
					if (use.code in refused) {
						respond(
							"""{"error":{"code":496,"message":"Condition not met (level gt 19)"}}""",
							HttpStatusCode(496, "Conditions not met"),
						)
					} else {
						val heal = checkNotNull(food[use.code]).heal
						val held = state.holding().toMutableMap()
						held.merge(use.code, -use.quantity, Int::plus)
						state = state.withHolding(held).copy(hp = (state.hp + heal * use.quantity).coerceAtMost(state.maxHp))
						respond(
							json.encodeToString(
								GameEnvelope.serializer(UseItemActionData.serializer()),
								GameEnvelope(UseItemActionData(cooldown(), item(use.code, heal), state)),
							),
						)
					}
				}

				"my/${character.name}/action/rest" -> {
					val restored = state.maxHp - state.hp
					state = state.copy(hp = state.maxHp)
					respond(envelope(RestActionData.serializer(), RestActionData(cooldown(), restored, state)))
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		return CombatService(gameApi, MovementService(gameApi, emptyWorld()), catalog) to requests
	}

	/** Minimal mirror of the move request body, for landing the mock's moves. */
	@Serializable
	private data class MoveRequestProbe(val x: Int, val y: Int, @SerialName("map_id") val mapId: Int? = null)

	/** A plain standard-access tile — the fought monster's home. */
	private fun monsterTile(x: Int, y: Int, mapId: Int) = GameMap(
		mapId = mapId,
		name = "Monster spot",
		skin = "tiles",
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	/**
	 * A [CombatService] over a scripted transport mirroring the drift
	 * shape: the fight action succeeds only from [tile]'s map — from
	 * anywhere else the game answers its 598 "Monster not found on this
	 * map." (and always, when the monster [despawned]) — a character read
	 * serves the live position, and a move lands on its body's
	 * destination. Captures each request's path.
	 */
	private fun fightScript(
		snapshot: Character,
		live: Character,
		tile: GameMap,
		despawned: Boolean = false,
	): Pair<CombatService, MutableList<String>> {
		val requests = mutableListOf<String>()
		var state = live
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path
			when (path) {
				"my/${snapshot.name}/action/fight" ->
					if (!despawned && state.mapId == tile.mapId) {
						val fought = state.copy(hp = state.maxHp)
						state = fought
						respond(
							json.encodeToString(
								GameEnvelope.serializer(FightActionData.serializer()),
								GameEnvelope(
									FightActionData(
										cooldown = cooldown(),
										fight = CharacterFight(
											result = FightResult.WIN,
											turns = 2,
											opponent = "chicken",
											logs = emptyList(),
											characters = listOf(
												CharacterMultiFightResult(fought.name, xp = 1, gold = 0, drops = emptyList(), finalHp = fought.hp),
											),
										),
										characters = listOf(fought),
									),
								),
							),
						)
					} else {
						respond(
							"""{"error":{"code":598,"message":"Monster not found on this map."}}""",
							HttpStatusCode(598, "Monster not found on this map."),
						)
					}

				"characters/${snapshot.name}" -> respond(
					json.encodeToString(GameEnvelope.serializer(Character.serializer()), GameEnvelope(state)),
				)

				"my/${snapshot.name}/action/move" -> {
					val body = checkNotNull((request.body as? TextContent)?.text, { "a move must carry a body" })
					val probe = json.decodeFromString(MoveRequestProbe.serializer(), body)
					state = state.copy(x = probe.x, y = probe.y, mapId = checkNotNull(probe.mapId))
					respond(
						json.encodeToString(
							GameEnvelope.serializer(MoveActionData.serializer()),
							GameEnvelope(MoveActionData(cooldown(), tile, emptyList(), state)),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http)
		return CombatService(gameApi, MovementService(gameApi, emptyWorld())) to requests
	}

	@Test
	fun `a fight refused because the snapshot went stale re-reads the character, re-walks and refights`() = runTest {
		// The live 598: the snapshot claims Cloud stands on the chicken tile
		// while he really parks at the bank (a group-up's gear trip, manual
		// play) — the fight lands on a map without monsters. The old task
		// cycle answered that with a no-op re-walk and four refusals per
		// pass, every pass, forever; the recovery re-reads the character
		// live, walks back to the tile from the real position and fights.
		val snapshot = sampleCharacter(name = "Cloud", x = 2, y = 0, mapId = 277).copy(hp = 100, maxHp = 100)
		val tile = monsterTile(x = 2, y = 0, mapId = 277)
		val live = sampleCharacter(name = "Cloud", x = 4, y = 1, mapId = 334).copy(hp = 100, maxHp = 100)
		val (service, requests) = fightScript(snapshot, live, tile)

		val after = service.fightAt(snapshot, tile)

		assertEquals(277, after.mapId)
		assertEquals(100, after.hp)
		assertEquals(
			listOf(
				"my/Cloud/action/fight",    // refused from the real position
				"characters/Cloud",         // the live re-read the refusal earns
				"my/Cloud/action/move",     // walking back from where he really stands
				"my/Cloud/action/fight",    // fought on the tile
			),
			requests,
			"the drift is recovered by re-reading and re-walking, then the fight goes through",
		)
	}

	@Test
	fun `a fight the live read confirms from the tile is a genuine despawn and propagates`() = runTest {
		// A 598 answered while the character really stands on the monster's
		// tile is the monster's own doing — a despawn, a closed event window
		// — and the caller's despawn handling takes over (the task cycle
		// re-walks bounded, the grind releases the chunk): the recovery
		// must not mask it behind a silent retry.
		val snapshot = sampleCharacter(name = "Cloud", x = 2, y = 0, mapId = 277).copy(hp = 100, maxHp = 100)
		val tile = monsterTile(x = 2, y = 0, mapId = 277)
		val (service, requests) = fightScript(snapshot, snapshot, tile, despawned = true)

		val failure = assertFailsWith<GameApiException> { service.fightAt(snapshot, tile) }

		assertEquals(598, failure.statusCode)
		assertEquals(
			listOf("my/Cloud/action/fight", "characters/Cloud"),
			requests,
			"one refusal, one live confirmation — the despawn surfaces instead of a silent retry",
		)
	}

	@Test
	fun `food that covers the missing HP skips the rest`() = runTest {
		val character = sampleCharacter(
			name = "Cloud",
			inventory = inventory("apple" to 2),
		).copy(hp = 40, maxHp = 100)
		val (service, requests) = script(character, catalog(item("apple", 50)))

		val after = service.recover(character)

		assertEquals(listOf("my/Cloud/action/use"), requests.map { it.first }, "no rest when food heals to full")
		assertEquals(100, after.hp)
		assertEquals(emptyMap(), after.holding(), "both apples were eaten in one action")
	}

	@Test
	fun `a healthy fighter is returned untouched by the recovery gate`() = runTest {
		val character = sampleCharacter(name = "Cloud").copy(hp = 100, maxHp = 100)
		val (service, requests) = script(character, catalog(item("apple", 50)))

		val after = service.restIfWounded(character)

		assertEquals(character, after)
		assertEquals(emptyList(), requests.map { it.first }, "no action fires above the 55% gate")
	}

	@Test
	fun `a wounded fighter gets one food-then-rest recovery through the gate`() = runTest {
		val character = sampleCharacter(
			name = "Cloud",
			inventory = inventory("apple" to 1),
		).copy(hp = 40, maxHp = 100)
		val (service, requests) = script(character, catalog(item("apple", 50)))

		val after = service.restIfWounded(character)

		// One recover: the apple covers most of the gap, the rest finishes
		// to full — the gate then sees HP above the shared floor and ends.
		assertEquals(listOf("my/Cloud/action/use", "my/Cloud/action/rest"), requests.map { it.first })
		assertEquals(100, after.hp)
	}

	@Test
	fun `the least wasteful food wins over a stronger one`() = runTest {
		val character = sampleCharacter(
			name = "Cloud",
			inventory = inventory("feast" to 1, "apple" to 2),
		).copy(hp = 10, maxHp = 100)
		val (service, requests) = script(character, catalog(item("apple", 50), item("feast", 800)))

		val after = service.recover(character)

		assertEquals(listOf("my/Cloud/action/use"), requests.map { it.first })
		assertEquals(mapOf("feast" to 1), after.holding(), "the 800-HP feast is kept: two apples cover the 90 missing HP with less waste")
		assertEquals(100, after.hp)
	}

	@Test
	fun `different foods are one eat action each`() = runTest {
		val character = sampleCharacter(
			name = "Cloud",
			inventory = inventory("apple" to 1, "bread" to 1),
		).copy(hp = 10, maxHp = 100)
		val (service, requests) = script(character, catalog(item("apple", 50), item("bread", 40)))

		service.recover(character)

		assertEquals(
			listOf("my/Cloud/action/use", "my/Cloud/action/use"),
			requests.map { it.first },
			"one 3s action per item code: two codes, two actions",
		)
	}

	@Test
	fun `food that cannot cover is eaten, then rest heals the remainder`() = runTest {
		val character = sampleCharacter(
			name = "Cloud",
			inventory = inventory("apple" to 1),
		).copy(hp = 20, maxHp = 100)
		val (service, requests) = script(character, catalog(item("apple", 50)))

		val after = service.recover(character)

		assertEquals(
			listOf("my/Cloud/action/use", "my/Cloud/action/rest"),
			requests.map { it.first },
			"the apple is eaten first, the rest heals the remaining 30",
		)
		assertEquals(100, after.hp)
	}

	@Test
	fun `no carried food rests directly`() = runTest {
		val character = sampleCharacter(
			name = "Cloud",
			inventory = inventory("copper" to 5),
		).copy(hp = 20, maxHp = 100)
		val (service, requests) = script(character, catalog(item("apple", 50)))

		val after = service.recover(character)

		assertEquals(listOf("my/Cloud/action/rest"), requests.map { it.first })
		assertEquals(100, after.hp)
	}

	@Test
	fun `a full-HP character neither eats nor rests`() = runTest {
		val character = sampleCharacter(name = "Cloud", inventory = inventory("apple" to 1))
		val (service, requests) = script(character, catalog(item("apple", 50)))

		val after = service.recover(character)

		assertEquals(character, after)
		assertEquals(emptyList(), requests)
	}

	@Test
	fun `a downed character eats and rests like any wounded one`() = runTest {
		val character = sampleCharacter(
			name = "Cloud",
			inventory = inventory("apple" to 1),
		).copy(hp = 0, maxHp = 100)
		val (service, requests) = script(character, catalog(item("apple", 50)))

		service.recover(character)

		assertEquals(
			listOf("my/Cloud/action/use", "my/Cloud/action/rest"),
			requests.map { it.first },
			"a respawned character still eats its food before resting",
		)
	}

	@Test
	fun `food above the character's level is left in the bag and the rest heals`() = runTest {
		val porkchop = item("cooked_porkchop", 225, listOf(Condition("level", ConditionOperator.GT, 19)))
		val character = sampleCharacter(
			name = "Renoir",
			inventory = inventory("cooked_porkchop" to 2),
		).copy(hp = 20, maxHp = 100)
		val (service, requests) = script(character, catalog(porkchop))

		val after = service.recover(character)

		assertEquals(
			listOf("my/Renoir/action/rest"),
			requests.map { it.first },
			"a level-1 character never tries to eat level-20 food",
		)
		assertEquals(mapOf("cooked_porkchop" to 2), after.holding())
		assertEquals(100, after.hp)
	}

	@Test
	fun `a food the game still refuses with 496 falls back to rest`() = runTest {
		val character = sampleCharacter(
			name = "Renoir",
			inventory = inventory("mystery_food" to 1),
		).copy(hp = 20, maxHp = 100)
		val (service, requests) = script(
			character,
			catalog(item("mystery_food", 50)),
			refused = setOf("mystery_food"),
		)

		val after = service.recover(character)

		assertEquals(
			listOf("my/Renoir/action/use", "my/Renoir/action/rest"),
			requests.map { it.first },
			"the refusal is not retried, the character rests instead",
		)
		assertEquals(100, after.hp)
	}

	@Test
	fun `a team fight records each participant's cooldown on their timegate`() = runTest {
		val leader = sampleCharacter(name = "Cloud")
		val ally = sampleCharacter(name = "Renoir").copy(cooldownExpiration = "2026-12-03T00:00:30Z")
		val fight = CharacterFight(
			result = FightResult.WIN,
			turns = 1,
			opponent = "chicken",
			logs = emptyList(),
			characters = emptyList(),
		)
		val requests = mutableListOf<String>()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path
			when (path) {
				"my/Cloud/action/fight" -> respond(
					envelope(FightActionData.serializer(), FightActionData(cooldown(), fight, listOf(leader, ally))),
				)
				"characters/Renoir" -> respond(envelope(Character.serializer(), ally))
				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val api = GameApi(GameApiConfig(), http)

		CombatService(api, MovementService(api, emptyWorld())).fightTeam("Cloud", listOf("Renoir"), "group-up")

		assertEquals(listOf("my/Cloud/action/fight", "characters/Renoir"), requests)
		assertEquals(
			Instant.parse("2026-12-03T00:00:30Z"),
			api.readyAt("Renoir"),
			"the participant's gate must know the fight cooldown",
		)
	}

	// --- the pure planner ---

	@Test
	fun `the planner prefers an exact cover over overshooting`() {
		val units = listOf(FoodUnit("feast", 800), FoodUnit("apple", 50), FoodUnit("apple", 50))

		assertEquals(
			listOf(FoodUnit("apple", 50), FoodUnit("apple", 50)),
			planFood(units, missing = 100),
		)
	}

	@Test
	fun `the planner minimizes the overshoot when no exact cover exists`() {
		val units = listOf(FoodUnit("a", 90), FoodUnit("b", 60), FoodUnit("c", 40))

		assertEquals(
			100,
			planFood(units, missing = 100).sumOf { it.heal },
			"60 + 40 covers 100 exactly, better than 90 + 40",
		)
	}

	@Test
	fun `the planner eats everything when the bag cannot cover the missing HP`() {
		val units = listOf(FoodUnit("apple", 50), FoodUnit("apple", 50))

		assertEquals(units, planFood(units, missing = 120))
	}

	@Test
	fun `the planner has nothing to do with no missing HP or no food`() {
		assertEquals(emptyList(), planFood(listOf(FoodUnit("apple", 50)), missing = 0))
		assertEquals(emptyList(), planFood(emptyList(), missing = 100))
	}
}
