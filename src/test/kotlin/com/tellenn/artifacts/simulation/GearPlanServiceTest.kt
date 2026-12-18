package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.npc.NPC
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import org.mockito.Mockito
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The gear plan over a scripted game API, catalog and bank: stock-aware best
 * picks, resist-aware scores, and a degraded answer when the bank is down.
 */
class GearPlanServiceTest {

	private val hero: Character = sampleCharacter(name = "Cloud", weaponSlot = "wooden_stick").copy(
		level = 5,
		ring1Slot = "copper_ring",
	)

	private val chicken = monster()

	private val catalog = listOf(
		item("wooden_stick", "weapon", attack(10)),
		item("iron_sword", "weapon", attack(50), level = 3),
		item("steel_sword", "weapon", attack(80), level = 9),
		item("earth_blade", "weapon", attack(30, element = "earth")),
		item("copper_ring", "ring", SimpleEffect("hp", 5, "HP.")),
		item("gold_ring", "ring", SimpleEffect("hp", 20, "HP.")),
		item("battle_idol", "artifact", attack(30)),
		item("wisdom_idol", "artifact", SimpleEffect("wisdom", 10, "Wise.")),
		item("copper_ore", "resource"),
	)

	@Test
	fun `options keep the slot type and the character's level`() = runTest {
		val plan = plan(bank = mapOf("iron_sword" to 1, "steel_sword" to 1, "copper_ore" to 5))

		val weapon = slot(plan, "weapon")
		assertEquals(listOf("iron_sword"), weapon.options.map { it.code }, "level 9 is above the character")
		assertTrue(plan.slots.none { slot -> slot.options.any { it.code == "copper_ore" } })
	}

	@Test
	fun `best is the highest score strictly above worn`() = runTest {
		val plan = plan(bank = mapOf("iron_sword" to 1, "gold_ring" to 1))

		val weapon = slot(plan, "weapon")
		assertEquals("wooden_stick", weapon.worn?.code)
		assertEquals("iron_sword", weapon.best)

		val ring = slot(plan, "ring1")
		assertEquals("copper_ring", ring.worn?.code)
		assertEquals("gold_ring", ring.best)
		assertNull(slot(plan, "helmet").best, "an empty slot with no bank option stays empty")
	}

	@Test
	fun `two ring slots never reuse one bank unit`() = runTest {
		val bare = hero.copy(ring1Slot = "")
		val plan = plan(character = bare, bank = mapOf("gold_ring" to 1))

		assertEquals("gold_ring", slot(plan, "ring1").best)
		assertNull(slot(plan, "ring2").best, "the single ring is already spent on ring1")
	}

	@Test
	fun `a resisted element scores lower`() = runTest {
		val resistant = monster(resFire = 100)
		val plan = plan(
			monster = resistant,
			bank = mapOf("iron_sword" to 1, "earth_blade" to 1),
		)

		val best = slot(plan, "weapon").best
		assertEquals("earth_blade", best, "50 fire against 100% resistance is worth nothing")
	}

	@Test
	fun `three artifact slots never reuse one artifact even with stock`() = runTest {
		val plan = plan(bank = mapOf("battle_idol" to 2))

		assertEquals("battle_idol", slot(plan, "artifact1").best)
		assertNull(slot(plan, "artifact2").best, "the second copy may not fill a second slot")
		assertNull(slot(plan, "artifact3").best)
		assertEquals(
			2,
			slot(plan, "artifact2").options.first { it.code == "battle_idol" }.stock,
			"the options still show the bank stock",
		)
	}

	@Test
	fun `a worn artifact is not planned for another slot`() = runTest {
		val dressed = hero.copy(artifact2Slot = "battle_idol")
		val plan = plan(character = dressed, bank = mapOf("battle_idol" to 1))

		assertNull(slot(plan, "artifact1").best)
		assertNull(slot(plan, "artifact2").best)
		assertEquals("battle_idol", slot(plan, "artifact2").worn?.code)
	}

	@Test
	fun `an unreadable bank degrades to worn only`() = runTest {
		val plan = plan(bank = null)

		assertFalse(plan.bankKnown)
		assertTrue(plan.slots.all { it.options.isEmpty() && it.best == null })
		assertEquals("wooden_stick", slot(plan, "weapon").worn?.code)
	}

	@Test
	fun `an unknown character fails with the game's error`() = runTest {
		val service = service()

		assertFailsWith<GameApiException> { service.plan("Nobody", "chicken") }
	}

	// --- fixtures ---

	private suspend fun plan(
		character: Character = hero,
		monster: Monster = chicken,
		bank: Map<String, Int>?,
	): GearPlanView = service(character, monster, bank).plan(character.name, monster.code)

	private fun service(
		character: Character = hero,
		monster: Monster = chicken,
		bank: Map<String, Int>? = emptyMap(),
	): GearPlanService = GearPlanService(gameApi(character, monster), FakeCatalog(catalog), bank(bank))

	private fun slot(plan: GearPlanView, slot: String) = plan.slots.first { it.slot == slot }

	private fun gameApi(character: Character, monster: Monster): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when (path) {
				"characters/${character.name}" -> respond(envelope(Character.serializer(), character))
				"monsters/${monster.code}" -> respond(envelope(Monster.serializer(), monster))
				else -> respond("", HttpStatusCode.NotFound)
			}
		}
		val http = GameApiHttp(GameApiConfig(), GameApiHttp.DEFAULT_JSON, HttpClient(engine))
		return GameApi(GameApiConfig(), http)
	}

	/** A bank mock: [stock], or a failing read when null. */
	private fun bank(stock: Map<String, Int>?): BankService {
		val bank = Mockito.mock(BankService::class.java)
		runBlocking {
			if (stock == null) {
				Mockito.`when`(bank.contents()).thenThrow(RuntimeException("mongo is down"))
			} else {
				Mockito.`when`(bank.contents()).thenReturn(stock)
			}
		}
		return bank
	}

	private fun item(code: String, type: String, effect: SimpleEffect? = null, level: Int = 1) = Item(
		name = code.replace('_', ' '),
		code = code,
		level = level,
		type = type,
		subtype = "",
		description = "A scripted item.",
		tradeable = true,
		effects = listOfNotNull(effect),
	)

	private fun attack(value: Int, element: String = "fire") = SimpleEffect("attack_$element", value, "Attack.")

	private fun monster(resFire: Int = 0) = Monster(
		name = "Chicken",
		code = "chicken",
		level = 1,
		type = MonsterType.NORMAL,
		hp = 150,
		attackFire = 10,
		attackEarth = 0,
		attackWater = 0,
		attackAir = 0,
		resFire = resFire,
		resEarth = 0,
		resWater = 0,
		resAir = 0,
		criticalStrike = 0,
		initiative = 0,
		minGold = 1,
		maxGold = 2,
		drops = emptyList(),
	)

	private inline fun <reified T> envelope(serializer: KSerializer<T>, value: T): String =
		GameApiHttp.DEFAULT_JSON.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	private class FakeCatalog(private val items: List<Item>) : CatalogCache {
		override suspend fun items(): List<Item> = items
		override suspend fun monsters(): List<Monster> = emptyList()
		override suspend fun resources(): List<Resource> = emptyList()
		override suspend fun npcs(): List<NPC> = emptyList()
		override suspend fun npcItems(): List<NPCItem> = emptyList()
		override suspend fun putItem(item: Item) = Unit
		override suspend fun putMonster(monster: Monster) = Unit
		override suspend fun putResource(resource: Resource) = Unit
		override suspend fun putNpc(npc: NPC) = Unit
		override suspend fun replace(
			items: List<Item>,
			monsters: List<Monster>,
			resources: List<Resource>,
			npcs: List<NPC>,
			npcItems: List<NPCItem>,
		) = Unit
	}
}
