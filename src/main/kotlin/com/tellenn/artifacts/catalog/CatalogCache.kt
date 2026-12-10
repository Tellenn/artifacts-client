package com.tellenn.artifacts.catalog

import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.npc.NPC
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.resource.Resource
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.repository.MongoRepository
import org.springframework.stereotype.Service

/**
 * Shared read cache for the immutable reference catalogs (items, monsters).
 *
 * The catalogs change rarely but are read constantly by every character loop,
 * so they are persisted in Mongo and refreshed in one shot at boot instead of
 * being re-fetched call by call (see docs/deployment.md, rate limits).
 */
interface CatalogCache {

	/** Every known item, loaded from the store on first use. */
	suspend fun items(): List<Item>

	/** Every known monster, loaded from the store on first use. */
	suspend fun monsters(): List<Monster>

	/** Every known resource, loaded from the store on first use. */
	suspend fun resources(): List<Resource>

	/** Every known NPC, loaded from the store on first use. */
	suspend fun npcs(): List<NPC>

	/** Every NPC item listing (buy/sell prices), loaded from the store on first use. */
	suspend fun npcItems(): List<NPCItem>

	/** Upserts one item fetched upstream on a cache miss. */
	suspend fun putItem(item: Item)

	/** Upserts one monster fetched upstream on a cache miss. */
	suspend fun putMonster(monster: Monster)

	/** Upserts one resource fetched upstream on a cache miss. */
	suspend fun putResource(resource: Resource)

	/** Upserts one NPC fetched upstream on a cache miss. */
	suspend fun putNpc(npc: NPC)

	/** Replaces the persisted catalogs with a fresh snapshot (boot sync). */
	suspend fun replace(
		items: List<Item>,
		monsters: List<Monster>,
		resources: List<Resource>,
		npcs: List<NPC>,
		npcItems: List<NPCItem>,
	)
}

/**
 * One catalog entry as persisted in Mongo: the canonical API payload as JSON
 * (kotlinx-serialization, the project's single codec) keyed by its game code.
 */
@Document("catalog_items")
class ItemCatalogRecord {
	@Id
	var code: String = ""
	var payload: String = ""

	constructor()
	constructor(code: String, payload: String) {
		this.code = code
		this.payload = payload
	}
}

/** Items in the `catalog_items` collection. */
interface ItemCatalogRepository : MongoRepository<ItemCatalogRecord, String>

/** One monster as persisted in Mongo: the canonical API payload as JSON, keyed by code. */
@Document("catalog_monsters")
class MonsterCatalogRecord {
	@Id
	var code: String = ""
	var payload: String = ""

	constructor()
	constructor(code: String, payload: String) {
		this.code = code
		this.payload = payload
	}
}

/** Monsters in the `catalog_monsters` collection. */
interface MonsterCatalogRepository : MongoRepository<MonsterCatalogRecord, String>

/** One resource as persisted in Mongo: the canonical API payload as JSON, keyed by code. */
@Document("catalog_resources")
class ResourceCatalogRecord {
	@Id
	var code: String = ""
	var payload: String = ""

	constructor()
	constructor(code: String, payload: String) {
		this.code = code
		this.payload = payload
	}
}

/** Resources in the `catalog_resources` collection. */
interface ResourceCatalogRepository : MongoRepository<ResourceCatalogRecord, String>

/** One NPC as persisted in Mongo: the canonical API payload as JSON, keyed by code. */
@Document("catalog_npcs")
class NpcCatalogRecord {
	@Id
	var code: String = ""
	var payload: String = ""

	constructor()
	constructor(code: String, payload: String) {
		this.code = code
		this.payload = payload
	}
}

/** NPCs in the `catalog_npcs` collection. */
interface NpcCatalogRepository : MongoRepository<NpcCatalogRecord, String>

/** The whole NPC item listing as one JSON snapshot document (id `all`). */
@Document("catalog_npc_items")
class NpcItemCatalogRecord {
	@Id
	var id: String = ""
	var payload: String = ""

	constructor()
	constructor(id: String, payload: String) {
		this.id = id
		this.payload = payload
	}
}

/** NPC item listings in the `catalog_npc_items` collection. */
interface NpcItemCatalogRepository : MongoRepository<NpcItemCatalogRecord, String>

/**
 * Mongo-backed [CatalogCache]: entries live in Mongo as JSON payloads and are
 * decoded once into an in-memory snapshot. [replace] is the boot sync's write
 * path; [putItem] / [putMonster] keep the snapshot current on misses.
 */
@Service
class MongoCatalogCache(
	private val itemRecords: ItemCatalogRepository,
	private val monsterRecords: MonsterCatalogRepository,
	private val resourceRecords: ResourceCatalogRepository,
	private val npcRecords: NpcCatalogRepository,
	private val npcItemRecords: NpcItemCatalogRepository,
) : CatalogCache {

	private val json = GameApiHttp.DEFAULT_JSON
	private val mutex = Mutex()

	@Volatile
	private var itemSnapshot: List<Item>? = null

	@Volatile
	private var monsterSnapshot: List<Monster>? = null

	@Volatile
	private var resourceSnapshot: List<Resource>? = null

	@Volatile
	private var npcSnapshot: List<NPC>? = null

	@Volatile
	private var npcItemSnapshot: List<NPCItem>? = null

	override suspend fun items(): List<Item> = itemSnapshot ?: mutex.withLock {
		itemSnapshot ?: itemRecords.findAll()
			.mapNotNull { decode(it.payload, Item.serializer()) }
			.also { itemSnapshot = it }
	}

	override suspend fun monsters(): List<Monster> = monsterSnapshot ?: mutex.withLock {
		monsterSnapshot ?: monsterRecords.findAll()
			.mapNotNull { decode(it.payload, Monster.serializer()) }
			.also { monsterSnapshot = it }
	}

	override suspend fun resources(): List<Resource> = resourceSnapshot ?: mutex.withLock {
		resourceSnapshot ?: resourceRecords.findAll()
			.mapNotNull { decode(it.payload, Resource.serializer()) }
			.also { resourceSnapshot = it }
	}

	override suspend fun npcs(): List<NPC> = npcSnapshot ?: mutex.withLock {
		npcSnapshot ?: npcRecords.findAll()
			.mapNotNull { decode(it.payload, NPC.serializer()) }
			.also { npcSnapshot = it }
	}

	override suspend fun npcItems(): List<NPCItem> = npcItemSnapshot ?: mutex.withLock {
		npcItemSnapshot ?: npcItemRecords.findById(SNAPSHOT_ID)
			.map { record -> decode(record.payload, ListSerializer(NPCItem.serializer())) ?: emptyList() }
			.orElse(emptyList())
			.also { npcItemSnapshot = it }
	}

	override suspend fun putItem(item: Item) = mutex.withLock {
		itemRecords.save(ItemCatalogRecord(item.code, json.encodeToString(Item.serializer(), item)))
		itemSnapshot = itemSnapshot?.filterNot { it.code == item.code }?.plus(item)
	}

	override suspend fun putMonster(monster: Monster) = mutex.withLock {
		monsterRecords.save(MonsterCatalogRecord(monster.code, json.encodeToString(Monster.serializer(), monster)))
		monsterSnapshot = monsterSnapshot?.filterNot { it.code == monster.code }?.plus(monster)
	}

	override suspend fun putResource(resource: Resource) = mutex.withLock {
		resourceRecords.save(ResourceCatalogRecord(resource.code, json.encodeToString(Resource.serializer(), resource)))
		resourceSnapshot = resourceSnapshot?.filterNot { it.code == resource.code }?.plus(resource)
	}

	override suspend fun putNpc(npc: NPC) = mutex.withLock {
		npcRecords.save(NpcCatalogRecord(npc.code, json.encodeToString(NPC.serializer(), npc)))
		npcSnapshot = npcSnapshot?.filterNot { it.code == npc.code }?.plus(npc)
	}

	override suspend fun replace(
		items: List<Item>,
		monsters: List<Monster>,
		resources: List<Resource>,
		npcs: List<NPC>,
		npcItems: List<NPCItem>,
	) = mutex.withLock {
		itemRecords.deleteAll()
		itemRecords.saveAll(items.map { ItemCatalogRecord(it.code, json.encodeToString(Item.serializer(), it)) })
		monsterRecords.deleteAll()
		monsterRecords.saveAll(monsters.map { MonsterCatalogRecord(it.code, json.encodeToString(Monster.serializer(), it)) })
		resourceRecords.deleteAll()
		resourceRecords.saveAll(resources.map { ResourceCatalogRecord(it.code, json.encodeToString(Resource.serializer(), it)) })
		npcRecords.deleteAll()
		npcRecords.saveAll(npcs.map { NpcCatalogRecord(it.code, json.encodeToString(NPC.serializer(), it)) })
		npcItemRecords.deleteAll()
		npcItemRecords.save(
			NpcItemCatalogRecord(SNAPSHOT_ID, json.encodeToString(ListSerializer(NPCItem.serializer()), npcItems)),
		)
		itemSnapshot = items
		monsterSnapshot = monsters
		resourceSnapshot = resources
		npcSnapshot = npcs
		npcItemSnapshot = npcItems
	}

	/** Decodes one persisted payload; a stale shape is dropped (the boot sync replaces it). */
	private fun <T> decode(payload: String, serializer: KSerializer<T>): T? =
		runCatching { json.decodeFromString(serializer, payload) }.getOrNull()

	private companion object {
		/** The single snapshot document's id. */
		const val SNAPSHOT_ID = "all"
	}
}
