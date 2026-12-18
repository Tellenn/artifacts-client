package com.tellenn.artifacts.advisor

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
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.services.BankService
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The advisor's orchestration over a scripted game API and bank: the pool, the
 * real battle engine, the baseline verdict and the bounded report.
 */
class CraftAdvisorServiceTest {

	private val cloud: Character = advisorCharacter().copy(
		level = 5,
		hp = 100,
		maxHp = 100,
		initiative = 10,
	)
	private val chicken = advisorMonster()
	private val sword = advisorItem(
		"iron_sword",
		effects = listOf(attack(110)),
		craft = recipe("copper_ore" to 2),
	)

	@Test
	fun `a winning craft is recommended and the report is reproducible`() = runTest {
		val service = service(bank = bank(mapOf("copper_ore" to 5)))

		val first = service.advise(AdvisorQuery(monster = "chicken", seed = 42))
		val second = service.advise(AdvisorQuery(monster = "chicken", seed = 42))

		val best = first.recommendations.first()
		assertEquals(1, best.setSize)
		assertEquals("iron_sword", best.items.single().code)
		assertEquals(30, best.wins, "the real engine wins every battle with 110 attack")
		assertEquals(100.0, best.winRate)
		assertTrue(best.items.single().craftableNow)
		assertTrue(first.recommendations.all { it.winRate == 100.0 })
		assertEquals(first, second, "the same seed reproduces the same report")
	}

	@Test
	fun `an already winnable baseline only lists faster crafts`() = runTest {
		val strong = advisorItem("strong_sword", effects = listOf(attack(110)))
		val stronger = advisorItem("stronger_sword", effects = listOf(attack(400)), craft = recipe("copper_ore" to 1))
		val service = service(
			character = cloud.copy(weaponSlot = "strong_sword", attackFire = 110),
			items = listOf(strong, stronger),
			bank = bank(mapOf("copper_ore" to 1)),
		)

		val report = service.advise(AdvisorQuery(monster = "chicken", seed = 7))

		assertTrue(report.baselineWinnable)
		assertEquals(listOf("stronger_sword"), report.recommendations.flatMap { it.items }.map { it.code })
	}

	@Test
	fun `a boss is reported as unsupported`() = runTest {
		val boss = advisorMonster(code = "boss", type = MonsterType.BOSS)
		val service = service(monsters = listOf(boss))

		val report = service.advise(AdvisorQuery(monster = "boss"))

		assertNotNull(report.unsupported)
		assertTrue(report.recommendations.isEmpty())
	}

	@Test
	fun `an unknown monster fails with the game's error`() = runTest {
		val service = service(monsters = emptyList())

		assertFailsWith<GameApiException> { service.advise(AdvisorQuery(monster = "unknown")) }
	}

	@Test
	fun `the craftable-now filter keeps only covered items`() = runTest {
		val service = service(bank = bank(emptyMap()), evaluator = upgradeStub())

		val filtered = service.advise(AdvisorQuery(monster = "chicken", craftableNow = true))

		assertTrue(filtered.recommendations.isEmpty())
		assertTrue(filtered.notes.any { it == CraftAdvisorService.NOTHING_CRAFTABLE_NOTE })
	}

	@Test
	fun `an unreadable bank marks availability unknown instead of failing`() = runTest {
		val service = service(bank = bank(null), evaluator = upgradeStub())

		val report = service.advise(AdvisorQuery(monster = "chicken", seed = 3))

		assertTrue(report.recommendations.isNotEmpty())
		assertTrue(report.recommendations.flatMap { it.items }.none { it.craftableNow })
		assertTrue(report.notes.any { it == CraftAdvisorService.BANK_UNKNOWN_NOTE })
	}

	@Test
	fun `an item above the character's craft skill is proposed but not craftable`() = runTest {
		val tooHigh = advisorItem("high_sword", effects = listOf(attack(110)), craft = craftRecipe(level = 9, materials = mapOf("copper_ore" to 1)))
		val service = service(items = listOf(tooHigh), bank = bank(mapOf("copper_ore" to 1)), evaluator = upgradeStub())

		val report = service.advise(AdvisorQuery(monster = "chicken", seed = 3))

		val item = report.recommendations.single().items.single()
		assertEquals("high_sword", item.code)
		assertFalse(item.craftableNow, "the skill level is not met")
	}

	@Test
	fun `an owned item is not proposed`() = runTest {
		val service = service(bank = bank(mapOf("iron_sword" to 1, "copper_ore" to 5)), evaluator = upgradeStub())

		val report = service.advise(AdvisorQuery(monster = "chicken", seed = 3))

		assertTrue(report.recommendations.isEmpty())
	}

	@Test
	fun `the gear overlay dresses the baseline, is echoed and is never proposed again`() = runTest {
		val stick = advisorItem("wooden_stick", effects = listOf(attack(10)))
		val armed = cloud.copy(weaponSlot = "wooden_stick", attackFire = 10)
		val service = service(
			character = armed,
			items = listOf(stick, sword),
			bank = bank(mapOf("copper_ore" to 5)),
		)

		val report = service.advise(AdvisorQuery(monster = "chicken", seed = 1, gear = mapOf("weapon" to "iron_sword")))

		assertEquals(mapOf("weapon" to "iron_sword"), report.query.gear)
		assertTrue(report.baselineWinnable, "the overlaid sword is what the baseline fights with")
		assertTrue(report.recommendations.flatMap { it.items }.none { it.code == "iron_sword" })
	}

	@Test
	fun `a recommendation carries its recipe with banked and missing units`() = runTest {
		val ore = advisorItem("copper_ore", type = "resource")
		val service = service(items = listOf(sword, ore), bank = bank(mapOf("copper_ore" to 5)))

		val report = service.advise(AdvisorQuery(monster = "chicken", seed = 42))

		val item = report.recommendations.first().items.single()
		assertEquals("weaponcrafting", item.craftSkill)
		val line = item.recipe.single()
		assertEquals("copper_ore", line.code)
		assertEquals("copper ore", line.name)
		assertEquals(2, line.quantity)
		assertEquals(2, line.banked)
		assertEquals(0, line.missing)
	}

	@Test
	fun `an unreadable bank reports the recipe unbanked`() = runTest {
		val service = service(bank = bank(null), evaluator = upgradeStub())

		val report = service.advise(AdvisorQuery(monster = "chicken", seed = 3))

		val line = report.recommendations.first().items.single().recipe.single()
		assertEquals(0, line.banked)
		assertEquals(2, line.missing)
	}

	@Test
	fun `an unknown gear slot is rejected before any read`() {
		assertFailsWith<IllegalArgumentException> {
			AdvisorQuery(monster = "chicken", gear = mapOf("utility1" to "fire_boost_potion")).validated()
		}
	}

	// --- fixtures ---

	/** The service over a scripted game API; the monster catalog answers the monster read. */
	private fun service(
		character: Character = cloud,
		items: List<Item> = listOf(sword),
		monsters: List<Monster> = listOf(chicken),
		bank: BankService = bank(mapOf("copper_ore" to 5)),
		evaluator: BattleEvaluator = SimulatedBattleEvaluator(),
	): CraftAdvisorService = CraftAdvisorService(gameApi(character, monsters), FakeCatalog(items, monsters), bank, evaluator)

	private fun gameApi(character: Character = cloud, monsters: List<Monster> = listOf(chicken)): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			val monster = monsters.firstOrNull { "monsters/${it.code}" == path }
			when {
				path == "characters/${character.name}" -> respond(envelope(Character.serializer(), character))
				monster != null -> respond(envelope(Monster.serializer(), monster))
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

	/** The baseline loses and every proposed loadout wins: isolates what was proposed. */
	private fun upgradeStub(): BattleEvaluator = stubEvaluator { candidate ->
		if (candidate.setSize == 0) 0 to 0.0 else 30 to 2.0
	}

	private inline fun <reified T> envelope(serializer: KSerializer<T>, value: T): String =
		GameApiHttp.DEFAULT_JSON.encodeToString(GameEnvelope.serializer(serializer), GameEnvelope(value))

	/** The catalog cache over fixed lists; the unused catalogs stay empty. */
	private class FakeCatalog(
		private val items: List<Item>,
		private val monsters: List<Monster>,
	) : CatalogCache {
		override suspend fun items(): List<Item> = items
		override suspend fun monsters(): List<Monster> = monsters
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
