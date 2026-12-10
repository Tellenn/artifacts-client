package com.tellenn.artifacts.catalog

import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.npc.NPC
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.npc.NPCType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import kotlinx.coroutines.test.runTest
import org.mockito.Mockito.argThat
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogCacheTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private fun item(code: String) = Item(
		name = code,
		code = code,
		level = 1,
		type = "resource",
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

	private fun resource(code: String) = Resource(code, code, GatheringSkill.MINING, 1, emptyList())

	private fun npc(code: String) = NPC(code, code, "d", NPCType.MERCHANT)

	@Test
	fun `items load persisted payloads and skip stale shapes`() = runTest {
		val itemRecords = mock(ItemCatalogRepository::class.java)
		val monsterRecords = mock(MonsterCatalogRepository::class.java)
		val resourceRecords = mock(ResourceCatalogRepository::class.java)
		val npcRecords = mock(NpcCatalogRepository::class.java)
		val npcItemRecords = mock(NpcItemCatalogRepository::class.java)
		`when`(itemRecords.findAll()).thenReturn(
			listOf(
				ItemCatalogRecord("copper_ore", json.encodeToString(Item.serializer(), item("copper_ore"))),
				ItemCatalogRecord("stale", """{"old":"shape"}"""),
			),
		)
		val cache = MongoCatalogCache(itemRecords, monsterRecords, resourceRecords, npcRecords, npcItemRecords)

		assertEquals(listOf(item("copper_ore")), cache.items())
	}

	@Test
	fun `replace persists both catalogs and serves them without reloading`() = runTest {
		val itemRecords = mock(ItemCatalogRepository::class.java)
		val monsterRecords = mock(MonsterCatalogRepository::class.java)
		val resourceRecords = mock(ResourceCatalogRepository::class.java)
		val npcRecords = mock(NpcCatalogRepository::class.java)
		val npcItemRecords = mock(NpcItemCatalogRepository::class.java)
		val cache = MongoCatalogCache(itemRecords, monsterRecords, resourceRecords, npcRecords, npcItemRecords)

		cache.replace(
			listOf(item("copper_ore")),
			listOf(monster("chicken")),
			listOf(resource("copper_rocks")),
			listOf(npc("merchant")),
			listOf(NPCItem("copper_ore", "merchant", "gold", buyPrice = 5)),
		)

		verify(itemRecords).deleteAll()
		verify(itemRecords).saveAll(
			argThat<Iterable<ItemCatalogRecord>> { records ->
				records.single().code == "copper_ore" &&
					records.single().payload == json.encodeToString(Item.serializer(), item("copper_ore"))
			},
		)
		verify(monsterRecords).deleteAll()
		verify(monsterRecords).saveAll(
			argThat<Iterable<MonsterCatalogRecord>> { records ->
				records.single().code == "chicken" &&
					records.single().payload == json.encodeToString(Monster.serializer(), monster("chicken"))
			},
		)
		verify(resourceRecords).deleteAll()
		verify(resourceRecords).saveAll(
			argThat<Iterable<ResourceCatalogRecord>> { records ->
				records.single().code == "copper_rocks" &&
					records.single().payload == json.encodeToString(Resource.serializer(), resource("copper_rocks"))
			},
		)
		assertEquals(listOf(item("copper_ore")), cache.items())
		assertEquals(listOf(monster("chicken")), cache.monsters())
		verify(npcRecords).deleteAll()
		verify(npcRecords).saveAll(
			argThat<Iterable<NpcCatalogRecord>> { records ->
				records.single().code == "merchant" &&
					records.single().payload == json.encodeToString(NPC.serializer(), npc("merchant"))
			},
		)
		assertEquals(listOf(resource("copper_rocks")), cache.resources())
		assertEquals(listOf(npc("merchant")), cache.npcs())
		verify(itemRecords, never()).findAll()
		verify(monsterRecords, never()).findAll()
		verify(resourceRecords, never()).findAll()
		verify(npcRecords, never()).findAll()
	}

	@Test
	fun `putItem upserts and keeps an already-loaded snapshot current`() = runTest {
		val itemRecords = mock(ItemCatalogRepository::class.java)
		val monsterRecords = mock(MonsterCatalogRepository::class.java)
		val resourceRecords = mock(ResourceCatalogRepository::class.java)
		val npcRecords = mock(NpcCatalogRepository::class.java)
		val npcItemRecords = mock(NpcItemCatalogRepository::class.java)
		`when`(itemRecords.findAll()).thenReturn(emptyList())
		val cache = MongoCatalogCache(itemRecords, monsterRecords, resourceRecords, npcRecords, npcItemRecords)
		assertEquals(emptyList(), cache.items())

		cache.putItem(item("wooden_stick"))

		verify(itemRecords).save(
			argThat<ItemCatalogRecord> { record ->
				record.code == "wooden_stick" &&
					record.payload == json.encodeToString(Item.serializer(), item("wooden_stick"))
			},
		)
		assertEquals(listOf(item("wooden_stick")), cache.items())
	}
}
