package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The simulation endpoint's logic over a scripted game API: the request's
 * overlay (gear, potions) changes what the local engine fights with, and the
 * response view is the report the front-end reads.
 */
class SimulationServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	/** The fighter: its 10 fire attack comes from the worn stick, like the live snapshot. */
	private val cloud = sampleCharacter(name = "Cloud", weaponSlot = "wooden_stick").copy(
		level = 5,
		hp = 100,
		maxHp = 100,
		attackFire = 10,
		initiative = 10,
	)

	private val chicken = monster(hp = 150, attackFire = 10)

	private val catalog = mapOf(
		"wooden_stick" to gear("wooden_stick", "weapon", SimpleEffect("attack_fire", 10, "A stick.")),
		"iron_sword" to gear("iron_sword", "weapon", SimpleEffect("attack_fire", 110, "A sword."), name = "Iron Sword"),
		"copper_ore" to gear("copper_ore", "resource"),
		"fire_boost_potion" to gear("fire_boost_potion", "utility", SimpleEffect("boost_dmg_fire", 10, "Hot.")),
	)

	@Test
	fun `the live loadout is simulated as is`() = runTest {
		val service = scripted()

		val view = service.simulate(SimulationRequest(character = "Cloud", monster = "chicken", runs = 10, seed = 1))

		assertEquals("Cloud", view.characterName)
		assertEquals("Chicken", view.monsterName)
		assertEquals(10, view.battles)
		assertEquals(0, view.wins, "10 attack cannot kill 150 HP before the monster kills the hero")
		assertEquals(0.0, view.winRate)
		assertEquals(0, view.consumablesTaken)
		assertTrue(view.sampleBattle.log.isEmpty(), "logs are dropped unless includeLogs is set")
	}

	@Test
	fun `the gear overlay swaps the worn item's effects in`() = runTest {
		val service = scripted()

		val view = service.simulate(
			SimulationRequest(
				character = "Cloud",
				monster = "chicken",
				runs = 10,
				seed = 1,
				gear = mapOf("weapon" to "iron_sword"),
				includeLogs = true,
			),
		)

		assertEquals(10, view.wins, "110 attack kills the chicken in two turns")
		assertEquals(100.0, view.winRate)
		assertTrue(view.sampleBattle.log.isNotEmpty(), "includeLogs keeps the sample narration")
		assertTrue(view.sampleBattle.log.any { it.contains("iron sword") || it.contains("attacks") })
	}

	@Test
	fun `the potion loadout replaces the equipped utilities`() = runTest {
		val service = scripted()

		val view = service.simulate(
			SimulationRequest(
				character = "Cloud",
				monster = "chicken",
				runs = 4,
				seed = 1,
				potions = mapOf("fire_boost_potion" to 1),
			),
		)

		assertEquals(4, view.consumablesTaken, "one boost potion drunk per simulated fight")
	}

	@Test
	fun `the loadout echoes every slot of the live snapshot`() = runTest {
		val service = scripted()

		val view = service.simulate(SimulationRequest(character = "Cloud", monster = "chicken", runs = 2, seed = 1))

		assertEquals(GearLoadout.SLOTS.keys.toList(), view.loadout.slots.map { it.slot })
		val weapon = view.loadout.slots.first { it.slot == "weapon" }
		assertEquals("wooden_stick", weapon.code)
		assertEquals("wooden_stick", weapon.name)
		assertEquals(LoadoutSource.WORN, weapon.source)
		val empty = view.loadout.slots.first { it.slot == "ring2" }
		assertEquals(null, empty.code)
		assertEquals(LoadoutSource.WORN, empty.source)
		assertEquals(emptyList(), view.loadout.potions)
	}

	@Test
	fun `the loadout marks only the overridden slots and lists the potion stacks`() = runTest {
		val service = scripted()

		val view = service.simulate(
			SimulationRequest(
				character = "Cloud",
				monster = "chicken",
				runs = 2,
				seed = 1,
				gear = mapOf("weapon" to "iron_sword"),
				potions = mapOf("fire_boost_potion" to 2),
			),
		)

		val slots = view.loadout.slots.associateBy { it.slot }
		assertEquals("iron_sword", slots.getValue("weapon").code)
		assertEquals("Iron Sword", slots.getValue("weapon").name, "the name comes from the cached catalog")
		assertEquals(LoadoutSource.OVERLAY, slots.getValue("weapon").source)
		assertEquals(LoadoutSource.WORN, slots.getValue("shield").source)
		assertEquals(listOf(PotionStackView("fire_boost_potion", "fire_boost_potion", 2)), view.loadout.potions)
	}

	@Test
	fun `an unknown gear slot is rejected before any game read`() = runTest {
		val service = scripted()

		assertFailsWith<IllegalArgumentException> {
			service.simulate(
				SimulationRequest(character = "Cloud", monster = "chicken", gear = mapOf("utility1" to "fire_boost_potion")),
			)
		}
	}

	@Test
	fun `an item that does not fit its slot is rejected`() = runTest {
		val service = scripted()

		assertFailsWith<IllegalArgumentException> {
			service.simulate(
				SimulationRequest(character = "Cloud", monster = "chicken", gear = mapOf("weapon" to "copper_ore")),
			)
		}
	}

	@Test
	fun `runs outside the supported range are rejected`() {
		assertFailsWith<IllegalArgumentException> { SimulationRequest("Cloud", "chicken", runs = 0).validated() }
		assertFailsWith<IllegalArgumentException> {
			SimulationRequest("Cloud", "chicken", runs = SimulationRequest.MAX_RUNS + 1).validated()
		}
	}

	@Test
	fun `a request without a monster is rejected`() {
		assertFailsWith<IllegalArgumentException> { SimulationRequest(character = "Cloud").validated() }
	}

	// --- fixtures ---

	/** A [SimulationService] over a game API answering the character, monster and item catalog reads. */
	private fun scripted(): SimulationService {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when {
				path == "characters/Cloud" -> respond(envelope(Character.serializer(), cloud))
				path == "monsters/chicken" -> respond(envelope(Monster.serializer(), chicken))
				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					respond(envelope(Item.serializer(), catalog.getValue(code)))
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		return SimulationService(GameApi(GameApiConfig(), http), FakeCatalog(catalog.values.toList()))
	}

	private class FakeCatalog(private val entries: List<Item>) : com.tellenn.artifacts.catalog.CatalogCache {
		override suspend fun items(): List<Item> = entries
		override suspend fun monsters() = error("unused")
		override suspend fun resources() = error("unused")
		override suspend fun npcs() = error("unused")
		override suspend fun npcItems() = error("unused")
		override suspend fun putItem(item: Item) = error("unused")
		override suspend fun putMonster(monster: com.tellenn.artifacts.api.model.monster.Monster) = error("unused")
		override suspend fun putResource(resource: com.tellenn.artifacts.api.model.resource.Resource) = error("unused")
		override suspend fun putNpc(npc: com.tellenn.artifacts.api.model.npc.NPC) = error("unused")
		override suspend fun replace(
			items: List<Item>,
			monsters: List<com.tellenn.artifacts.api.model.monster.Monster>,
			resources: List<com.tellenn.artifacts.api.model.resource.Resource>,
			npcs: List<com.tellenn.artifacts.api.model.npc.NPC>,
			npcItems: List<com.tellenn.artifacts.api.model.npc.NPCItem>,
		) = error("unused")
	}

	private fun gear(code: String, type: String, effect: SimpleEffect? = null, name: String = code) = Item(
		name = name,
		code = code,
		level = 1,
		type = type,
		subtype = "",
		description = "A scripted item.",
		tradeable = true,
		effects = listOfNotNull(effect),
	)

	private fun monster(hp: Int, attackFire: Int) = Monster(
		name = "Chicken",
		code = "chicken",
		level = 1,
		type = MonsterType.NORMAL,
		hp = hp,
		attackFire = attackFire,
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

	private inline fun <reified T> envelope(serializer: kotlinx.serialization.KSerializer<T>, value: T) =
		json.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))
}
