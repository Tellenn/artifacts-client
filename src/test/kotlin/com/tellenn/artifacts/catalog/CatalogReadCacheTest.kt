package com.tellenn.artifacts.catalog

import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.documentation.ItemsApi
import com.tellenn.artifacts.api.documentation.MonstersApi
import com.tellenn.artifacts.api.documentation.ResourcesApi
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.npc.NPC
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The catalog-backed read path: cached entries never touch HTTP, a miss is
 * fetched once and upserted, and list filters run on the local snapshot.
 */
class CatalogReadCacheTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private var calls = 0

	private fun http(body: String): GameApiHttp {
		val engine = MockEngine {
			calls++
			respond(body)
		}
		return GameApiHttp(GameApiConfig(token = "test-token"), json, HttpClient(engine))
	}

	private class FakeCatalog : CatalogCache {
		val items = mutableListOf<Item>()
		val monsters = mutableListOf<Monster>()
		val resources = mutableListOf<Resource>()
		val npcs = mutableListOf<NPC>()
		val npcItemList = mutableListOf<NPCItem>()
		val putItems = mutableListOf<Item>()
		override suspend fun items(): List<Item> = items.toList()
		override suspend fun monsters(): List<Monster> = monsters.toList()
		override suspend fun resources(): List<Resource> = resources.toList()
		override suspend fun npcs(): List<NPC> = npcs.toList()
		override suspend fun npcItems(): List<NPCItem> = npcItemList.toList()
		override suspend fun putItem(item: Item) {
			putItems += item
		}
		override suspend fun putMonster(monster: Monster) = Unit
		override suspend fun putResource(resource: Resource) = Unit
		override suspend fun putNpc(npc: NPC) = Unit
		override suspend fun replace(items: List<Item>, monsters: List<Monster>, resources: List<Resource>, npcs: List<NPC>, npcItems: List<NPCItem>) = Unit
	}

	private fun item(code: String, type: String = "resource") = Item(
		name = code,
		code = code,
		level = 1,
		type = type,
		subtype = "mining",
		description = "d",
		tradeable = true,
	)

	private fun monster(code: String) = Monster(
		name = code,
		code = code,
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
		initiative = 1,
		minGold = 0,
		maxGold = 1,
		drops = emptyList(),
	)

	@Test
	fun `get serves a cached item without any HTTP call`() = runTest {
		val catalog = FakeCatalog().apply { items += item("copper_ore") }
		val api = ItemsApi(http("unused"), catalog)

		assertEquals(item("copper_ore"), api.get("copper_ore"))
		assertEquals(0, calls)
	}

	@Test
	fun `get fetches an unknown code upstream once and caches it`() = runTest {
		val catalog = FakeCatalog()
		val payload = """{"data":${json.encodeToString(Item.serializer(), item("copper_ore"))}}"""
		val api = ItemsApi(http(payload), catalog)

		assertEquals(item("copper_ore"), api.get("copper_ore"))
		assertEquals(1, calls)
		assertEquals(listOf(item("copper_ore")), catalog.putItems)
	}

	@Test
	fun `getAll filters and paginates the local snapshot`() = runTest {
		val catalog = FakeCatalog().apply {
			items += item("copper_ore", type = "resource")
			items += item("copper_dagger", type = "weapon")
			items += item("copper_sword", type = "weapon")
		}
		val api = ItemsApi(http("unused"), catalog)

		val page = api.getAll(type = "weapon", page = 1, size = 1)

		assertEquals(2, page.total)
		assertEquals(2, page.pages)
		assertEquals(listOf(item("copper_dagger", type = "weapon")), page.data)
		assertEquals(0, calls)
	}

	@Test
	fun `monster reads are served from the snapshot`() = runTest {
		val catalog = FakeCatalog().apply { monsters += monster("chicken") }
		val api = MonstersApi(http("unused"), catalog)

		assertEquals(monster("chicken"), api.get("chicken"))
		assertEquals(0, calls)
	}

	@Test
	fun `resource filters run on the snapshot`() = runTest {
		val catalog = FakeCatalog().apply {
			resources += Resource("Ash Tree", "ash_tree", GatheringSkill.WOODCUTTING, 1, emptyList())
			resources += Resource("Copper Rocks", "copper_rocks", GatheringSkill.MINING, 2, emptyList())
		}
		val api = ResourcesApi(http("unused"), catalog)

		val page = api.getAll(skill = GatheringSkill.MINING)

		assertEquals(listOf("copper_rocks"), page.data.map { it.code })
		assertEquals(0, calls)
	}
}
