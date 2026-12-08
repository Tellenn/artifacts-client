package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.event.ActiveEvent
import com.tellenn.artifacts.api.model.event.Event
import com.tellenn.artifacts.api.model.event.EventContent
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.realtime.ActiveEventState
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CombatService
import com.tellenn.artifacts.services.CraftService
import com.tellenn.artifacts.services.EquipmentService
import com.tellenn.artifacts.services.GatheringService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.ProductionService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorldEventPriorityTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val kepo = sampleCharacter(name = "Kepo")
	private val tellenn = sampleCharacter(name = "Tellenn")
	private val cloud = sampleCharacter(name = "Cloud")

	private val ashEvent = eventDefinition("ash_event", MapContentType.RESOURCE, "ash_tree")
	private val chickenEvent = eventDefinition("chicken_event", MapContentType.MONSTER, "chicken")

	private val eventTile = tile(mapId = 271)
	private val ashResource = resource("ash_tree", GatheringSkill.WOODCUTTING, level = 1)
	private val chicken = monster()

	@Test
	fun `a gathering event goes to the gatherer whose skill matches`() = runTest {
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("ash_event", eventTile))) }
		val service = service(api(listOf(kepo, tellenn), listOf(ashEvent), resources = listOf(ashResource)), active)

		val task = service.taskFor("Kepo")

		assertTrue(task is WorldEventPriority.EventTask.Gather, "woodcutting event, woodworker: $task")
		assertEquals("ash_tree", (task as WorldEventPriority.EventTask.Gather).resource.code)
		assertNull(service.taskFor("Tellenn"), "the miner does not gather wood")
	}

	@Test
	fun `a gathering event below the gatherer's level is skipped`() = runTest {
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("ash_event", eventTile))) }
		val highLevel = resource("ash_tree", GatheringSkill.WOODCUTTING, level = 9)
		val service = service(api(listOf(kepo), listOf(ashEvent), resources = listOf(highLevel)), active)

		assertNull(service.taskFor("Kepo"), "woodcutting 1 cannot gather a level-9 resource")
	}

	@Test
	fun `a fighting event goes to the fighter only when the gate passes`() = runTest {
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("chicken_event", eventTile))) }

		val weak = service(api(listOf(cloud), listOf(chickenEvent), monsters = listOf(chicken)), active)
		assertNull(weak.taskFor("Cloud"), "no attack, no wins — the event is not attempted")

		val strongCloud = cloud.copy(attackFire = 100, initiative = 10)
		val strong = service(api(listOf(strongCloud), listOf(chickenEvent), monsters = listOf(chicken)), active)
		assertTrue(
			strong.taskFor("Cloud") is WorldEventPriority.EventTask.Fight,
			"a one-shot kill clears the >= 90% gate",
		)
	}

	@Test
	fun `the higher-level event wins`() = runTest {
		val oakEvent = eventDefinition("oak_event", MapContentType.RESOURCE, "oak_tree")
		val active = ActiveEventState().apply {
			replaceAll(listOf(activeEvent("ash_event", eventTile), activeEvent("oak_event", eventTile)))
		}
		val skilled = kepo.copy(woodcuttingLevel = 10)
		val api = api(
			listOf(skilled),
			listOf(ashEvent, oakEvent),
			resources = listOf(ashResource, resource("oak_tree", GatheringSkill.WOODCUTTING, level = 5)),
		)

		val task = service(api, active).taskFor("Kepo")

		assertEquals(
			"oak_tree",
			(task as WorldEventPriority.EventTask.Gather).resource.code,
			"among servable events, the higher level is the better one",
		)
	}

	@Test
	fun `an event with less than a minute left is dropped`() = runTest {
		val now = Instant.parse("2026-12-07T00:00:00Z")
		val active = ActiveEventState().apply {
			replaceAll(listOf(activeEvent("ash_event", eventTile, expiration = now.plusSeconds(30))))
		}
		val service = service(api(listOf(kepo), listOf(ashEvent), resources = listOf(ashResource)), active)
		service.clock = Clock.fixed(now, ZoneOffset.UTC)

		assertNull(service.taskFor("Kepo"), "30 seconds left: no time to reach and work it")
	}

	@Test
	fun `an expired event is skipped`() = runTest {
		val expired = activeEvent("ash_event", eventTile, expiration = Instant.now().minusSeconds(60))
		val active = ActiveEventState().apply { replaceAll(listOf(expired)) }
		val service = service(api(listOf(kepo), listOf(ashEvent), resources = listOf(ashResource)), active)

		assertNull(service.taskFor("Kepo"))
	}

	@Test
	fun `the step unclaims the interrupted chunk and clears the interrupt`() = runTest {
		val bus = InterCharacterBus()
		val interrupts = InterruptFlag()
		val active = ActiveEventState().apply { replaceAll(listOf(activeEvent("ash_event", eventTile))) }
		val service = service(api(listOf(kepo), listOf(ashEvent), resources = listOf(ashResource)), active, bus, interrupts)

		bus.queueWork(recipient = "Kepo", requester = "Renoir", itemCode = "ash_tree", quantity = 10)
		val chunk = bus.claim("Kepo")!!
		interrupts.request("Kepo", "event:ash_event")

		assertTrue(service.step("Kepo"), "the pass is spent on the event")

		val after = bus.queue().first { it.id == chunk.id }
		assertEquals(ChunkState.OPEN, after.state, "the chunk is unclaimed, its progress kept")
		assertNull(after.claimedBy)
		assertNull(interrupts.reasonOf("Kepo"), "the event pass is the interrupt's destination")

		// The event tile is unreachable in the empty test world: the event cools
		// down instead of starving the loop with a tight retry.
		assertTrue(!service.step("Kepo"))
	}

	// --- fixtures ---

	private fun service(
		api: GameApi,
		active: ActiveEventState,
		bus: InterCharacterBus = InterCharacterBus(),
		interrupts: InterruptFlag = InterruptFlag(),
	): WorldEventPriority {
		val movement = MovementService(api, emptyWorld())
		return WorldEventPriority(
			gameApi = api,
			movement = movement,
			production = ProductionService(movement, GatheringService(api), BankService(api), CraftService(api)),
			combat = CombatService(api),
			gear = TaskGearService(api, movement, BankService(api), EquipmentService(api)),
			bus = bus,
			interrupts = interrupts,
			activeEvents = active,
		)
	}

	private fun api(
		characters: List<Character>,
		events: List<Event>,
		resources: List<Resource> = emptyList(),
		monsters: List<Monster> = emptyList(),
	): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when {
				path == "events" -> respond(page(Event.serializer(), events))

				path.startsWith("characters/") -> {
					val name = path.removePrefix("characters/")
					respond(envelope(Character.serializer(), characters.first { it.name == name }))
				}

				path.startsWith("resources/") -> {
					val code = path.removePrefix("resources/")
					respond(envelope(Resource.serializer(), resources.first { it.code == code }))
				}

				path.startsWith("monsters/") -> {
					val code = path.removePrefix("monsters/")
					respond(envelope(Monster.serializer(), monsters.first { it.code == code }))
				}

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	private fun eventDefinition(code: String, type: MapContentType, content: String) = Event(
		name = code,
		code = code,
		content = EventContent(type = type, code = content),
		maps = emptyList(),
		duration = 60,
		rate = 100,
	)

	private fun activeEvent(
		code: String,
		map: GameMap,
		expiration: Instant = Instant.now().plusSeconds(3600),
	) = ActiveEvent(
		name = code,
		code = code,
		map = map,
		previousMap = map,
		duration = 60,
		expiration = expiration.toString(),
		createdAt = Instant.now().toString(),
	)

	private fun tile(mapId: Int) = GameMap(
		mapId = mapId,
		name = "Event tile",
		skin = "event",
		x = 4,
		y = 5,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun resource(code: String, skill: GatheringSkill, level: Int) = Resource(
		name = code,
		code = code,
		skill = skill,
		level = level,
		drops = listOf(DropRate(code = "ash_plank", rate = 1, minQuantity = 1, maxQuantity = 1)),
	)

	private fun monster() = Monster(
		name = "Chicken",
		code = "chicken",
		level = 1,
		type = MonsterType.NORMAL,
		hp = 10,
		attackFire = 1,
		attackEarth = 0,
		attackWater = 0,
		attackAir = 0,
		resFire = 0,
		resEarth = 0,
		resWater = 0,
		resAir = 0,
		criticalStrike = 0,
		initiative = 0,
		minGold = 1,
		maxGold = 2,
		drops = emptyList(),
	)

	private fun <T> page(serializer: KSerializer<T>, values: List<T>) = json.encodeToString(
		DataPage.serializer(serializer),
		DataPage(data = values, total = values.size, page = 1, size = 100, pages = 1),
	)

	private fun <T> envelope(serializer: KSerializer<T>, value: T) =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))
}
