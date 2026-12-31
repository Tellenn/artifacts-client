package com.tellenn.artifacts.api.documentation

import com.tellenn.artifacts.api.DocumentationApiBase
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.model.account.AccountDetails
import com.tellenn.artifacts.api.model.account.MyAccountDetails
import com.tellenn.artifacts.api.model.account.PendingItem
import com.tellenn.artifacts.api.model.account.RateLimitsData
import com.tellenn.artifacts.api.model.achievement.AccountAchievement
import com.tellenn.artifacts.api.model.achievement.Achievement
import com.tellenn.artifacts.api.model.achievement.AchievementType
import com.tellenn.artifacts.api.model.badge.Badge
import com.tellenn.artifacts.api.model.bank.Bank
import com.tellenn.artifacts.api.model.character.ActiveCharacter
import com.tellenn.artifacts.api.model.character.AddCharacter
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.character.DeleteCharacter
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.CharacterSnapshots
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.api.model.effect.Effect
import com.tellenn.artifacts.api.model.event.ActiveEvent
import com.tellenn.artifacts.api.model.event.Event
import com.tellenn.artifacts.api.model.ge.GEOrderType
import com.tellenn.artifacts.api.model.ge.GrandExchangeOrder
import com.tellenn.artifacts.api.model.ge.GrandExchangeOrderHistory
import com.tellenn.artifacts.api.model.ge.ItemType
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.api.model.leaderboard.AccountLeaderboard
import com.tellenn.artifacts.api.model.leaderboard.AccountLeaderboardType
import com.tellenn.artifacts.api.model.leaderboard.CharacterLeaderboard
import com.tellenn.artifacts.api.model.leaderboard.CharacterLeaderboardType
import com.tellenn.artifacts.api.model.log.GameLog
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.npc.NPC
import com.tellenn.artifacts.api.model.npc.NPCItem
import com.tellenn.artifacts.api.model.npc.NPCType
import com.tellenn.artifacts.api.model.offering.CharacterSeasonalOfferings
import com.tellenn.artifacts.api.model.offering.DailySeasonalOfferings
import com.tellenn.artifacts.api.model.raid.Raid
import com.tellenn.artifacts.api.model.raid.RaidLeaderboardEntry
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.RewardType
import com.tellenn.artifacts.api.model.season.SeasonReward
import com.tellenn.artifacts.api.model.simulation.CombatSimulationData
import com.tellenn.artifacts.api.model.simulation.CombatSimulationRequest
import com.tellenn.artifacts.api.model.skin.Skin
import com.tellenn.artifacts.api.model.stats.CharacterStats
import com.tellenn.artifacts.api.model.status.ServerStatus
import com.tellenn.artifacts.api.model.status.TokenResponse
import com.tellenn.artifacts.api.model.task.Skill
import com.tellenn.artifacts.api.model.task.TaskFull
import com.tellenn.artifacts.api.model.task.TaskType
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.serializer
import java.time.Instant

@OptIn(ExperimentalSerializationApi::class)
private inline fun <reified T : Enum<T>> T.queryValue(): String =
	serializer<T>().descriptor.getElementName(ordinal)

/** Monster catalog (`/monsters`). */
class MonstersApi(
	http: GameApiHttp,
	private val catalog: CatalogCache? = null,
) : DocumentationApiBase(http) {

	/** Browse the monster catalog, optionally filtered. */
	suspend fun getAll(
		name: String? = null,
		minLevel: Int? = null,
		maxLevel: Int? = null,
		drop: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<Monster> {
		val cache = catalog
		// Filters the local snapshot cannot reproduce faithfully still go upstream.
		if (cache == null || name != null || minLevel != null || maxLevel != null) {
			return fetchPage(
				"monsters", page, size,
				buildMap {
					name?.let { put("name", it) }
					minLevel?.let { put("min_level", it.toString()) }
					maxLevel?.let { put("max_level", it.toString()) }
					drop?.let { put("drop", it) }
				},
			)
		}
		return cache.monsters()
			.filter { drop == null || it.drops.any { dropRate -> dropRate.code == drop } }
			.toPage(page, size)
	}

	/** One monster catalog entry by code. */
	suspend fun get(code: String): Monster {
		val cache = catalog ?: return fetch<Monster>("monsters/$code")
		cache.monsters().firstOrNull { it.code == code }?.let { return it }
		return fetch<Monster>("monsters/$code").also { cache.putMonster(it) }
	}

	/** Raw upstream catalog, every page — used by the boot sync, bypasses the cache. */
	suspend fun fetchAll(): List<Monster> {
		val size = CATALOG_PAGE_SIZE
		val first = fetchPage<Monster>("monsters", page = 1, size = size)
		val all = first.data.toMutableList()
		for (page in 2..first.pages) all += fetchPage<Monster>("monsters", page = page, size = size).data
		return all
	}

	private companion object {
		const val CATALOG_PAGE_SIZE = 100
	}
}

/** Resource catalog (`/resources`). */
class ResourcesApi(
	http: GameApiHttp,
	private val catalog: CatalogCache? = null,
) : DocumentationApiBase(http) {

	/** Browse the resource catalog, optionally filtered. */
	suspend fun getAll(
		minLevel: Int? = null,
		maxLevel: Int? = null,
		skill: GatheringSkill? = null,
		drop: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<Resource> {
		val cache = catalog
		if (cache == null) {
			return fetchPage(
				"resources", page, size,
				buildMap {
					minLevel?.let { put("min_level", it.toString()) }
					maxLevel?.let { put("max_level", it.toString()) }
					skill?.let { put("skill", it.queryValue()) }
					drop?.let { put("drop", it) }
				},
			)
		}
		return cache.resources()
			.filter { minLevel == null || it.level >= minLevel }
			.filter { maxLevel == null || it.level <= maxLevel }
			.filter { skill == null || it.skill == skill }
			.filter { drop == null || it.drops.any { dropRate -> dropRate.code == drop } }
			.toPage(page, size)
	}

	/** One resource catalog entry by code. */
	suspend fun get(code: String): Resource {
		val cache = catalog ?: return fetch<Resource>("resources/$code")
		cache.resources().firstOrNull { it.code == code }?.let { return it }
		return fetch<Resource>("resources/$code").also { cache.putResource(it) }
	}

	/** Raw upstream catalog, every page — used by the boot sync, bypasses the cache. */
	suspend fun fetchAll(): List<Resource> {
		val size = CATALOG_PAGE_SIZE
		val first = fetchPage<Resource>("resources", page = 1, size = size)
		val all = first.data.toMutableList()
		for (page in 2..first.pages) all += fetchPage<Resource>("resources", page = page, size = size).data
		return all
	}

	private companion object {
		const val CATALOG_PAGE_SIZE = 100
	}
}

/** World maps (`/maps`). */
class MapsApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse world maps, optionally filtered. */
	suspend fun getAll(
		layer: MapLayer? = null,
		contentType: MapContentType? = null,
		contentCode: String? = null,
		hideBlockedMaps: Boolean? = null,
		hideEvent: Boolean? = null,
		transition: Boolean? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<GameMap> = fetchPage(
		"maps", page, size,
		buildMap {
			layer?.let { put("layer", it.queryValue()) }
			contentType?.let { put("content_type", it.queryValue()) }
			contentCode?.let { put("content_code", it) }
			hideBlockedMaps?.let { put("hide_blocked_maps", it.toString()) }
			hideEvent?.let { put("hide_event", it.toString()) }
			transition?.let { put("transition", it.toString()) }
		},
	)

	/** Browse maps on one raw lowercase layer. */
	suspend fun getLayer(
		layer: String,
		contentType: MapContentType? = null,
		contentCode: String? = null,
		hideBlockedMaps: Boolean? = null,
		hideEvent: Boolean? = null,
		transition: Boolean? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<GameMap> = fetchPage(
		"maps/$layer", page, size,
		buildMap {
			contentType?.let { put("content_type", it.queryValue()) }
			contentCode?.let { put("content_code", it) }
			hideBlockedMaps?.let { put("hide_blocked_maps", it.toString()) }
			hideEvent?.let { put("hide_event", it.toString()) }
			transition?.let { put("transition", it.toString()) }
		},
	)

	/** One map by layer and position. */
	suspend fun getTile(layer: String, x: Int, y: Int): GameMap =
		fetch("maps/$layer/$x/$y")

	/** One map by its numeric ID. */
	suspend fun getById(mapId: Int): GameMap = fetch("maps/id/$mapId")
}

/** NPC catalog (`/npcs/details`, `/npcs/items`). */
class NpcsApi(
	http: GameApiHttp,
	private val catalog: CatalogCache? = null,
) : DocumentationApiBase(http) {

	/** Browse NPC details, optionally filtered. */
	suspend fun getAll(
		name: String? = null,
		type: NPCType? = null,
		currency: String? = null,
		item: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<NPC> {
		val cache = catalog
		// The name filter's matching semantics are upstream's; keep it there.
		if (cache == null || name != null) {
			return fetchPage(
				"npcs/details", page, size,
				buildMap {
					name?.let { put("name", it) }
					type?.let { put("type", it.queryValue()) }
					currency?.let { put("currency", it) }
					item?.let { put("item", it) }
				},
			)
		}
		return cache.npcs()
			.filter { type == null || it.type == type }
			.filter { currency == null || it.items.any { listing -> listing.currency == currency } }
			.filter { item == null || it.items.any { listing -> listing.code == item } }
			.toPage(page, size)
	}

	/** One NPC by code. */
	suspend fun get(code: String): NPC {
		val cache = catalog ?: return fetch<NPC>("npcs/details/$code")
		cache.npcs().firstOrNull { it.code == code }?.let { return it }
		return fetch<NPC>("npcs/details/$code").also { cache.putNpc(it) }
	}

	/** Raw upstream catalog, every page — used by the boot sync, bypasses the cache. */
	suspend fun fetchAll(): List<NPC> {
		val size = CATALOG_PAGE_SIZE
		val first = fetchPage<NPC>("npcs/details", page = 1, size = size)
		val all = first.data.toMutableList()
		for (page in 2..first.pages) all += fetchPage<NPC>("npcs/details", page = page, size = size).data
		return all
	}

	private companion object {
		const val CATALOG_PAGE_SIZE = 100
	}

	/** Browse all NPC item listings, optionally filtered. */
	suspend fun getAllItems(
		code: String? = null,
		npc: String? = null,
		currency: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<NPCItem> {
		val cache = catalog
		val cached = cache?.npcItems().orEmpty()
		// Not synced yet (or genuinely empty): keep the upstream behaviour.
		if (cache == null || cached.isEmpty()) {
			return fetchPage(
				"npcs/items", page, size,
				buildMap {
					code?.let { put("code", it) }
					npc?.let { put("npc", it) }
					currency?.let { put("currency", it) }
				},
			)
		}
		return cached
			.filter { code == null || it.code == code }
			.filter { npc == null || it.npc == npc }
			.filter { currency == null || it.currency == currency }
			.toPage(page, size)
	}

	/** Item listings for one NPC. */
	suspend fun getItems(
		code: String,
		page: Int? = null,
		size: Int? = null,
	): DataPage<NPCItem> {
		val cache = catalog
		val cached = cache?.npcItems().orEmpty()
		if (cache == null || cached.isEmpty()) return fetchPage("npcs/items/$code", page, size)
		return cached.filter { it.npc == code }.toPage(page, size)
	}

	/** Raw upstream NPC item listings, every page — boot sync, bypasses the cache. */
	suspend fun fetchAllItems(): List<NPCItem> {
		val size = CATALOG_PAGE_SIZE
		val first = fetchPage<NPCItem>("npcs/items", page = 1, size = size)
		val all = first.data.toMutableList()
		for (page in 2..first.pages) all += fetchPage<NPCItem>("npcs/items", page = page, size = size).data
		return all
	}
}

/** Game events (`/events`, `/events/active`). */
class EventsApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse event definitions, optionally filtered by content type. */
	suspend fun getAll(
		type: MapContentType? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<Event> = fetchPage(
		"events", page, size,
		buildMap {
			type?.let { put("type", it.queryValue()) }
		},
	)

	/** Browse currently active events. */
	suspend fun active(page: Int? = null, size: Int? = null): DataPage<ActiveEvent> =
		fetchPage("events/active", page, size)
}

/** Raid catalog and leaderboards (`/raids`). */
class RaidsApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse raids, optionally filtered. */
	suspend fun getAll(
		name: String? = null,
		active: Boolean? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<Raid> = fetchPage(
		"raids", page, size,
		buildMap {
			name?.let { put("name", it) }
			active?.let { put("active", it.toString()) }
		},
	)

	/** One raid by code. */
	suspend fun get(code: String): Raid = fetch("raids/$code")

	/** One page of a raid's account leaderboard. */
	suspend fun leaderboard(
		code: String,
		page: Int? = null,
		size: Int? = null,
	): DataPage<RaidLeaderboardEntry> = fetchPage("raids/$code/leaderboard", page, size)
}

/** Task catalog and rewards (`/tasks/list`, `/tasks/rewards`). */
class TasksApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse tasks, optionally filtered. */
	suspend fun getAll(
		minLevel: Int? = null,
		maxLevel: Int? = null,
		skill: Skill? = null,
		type: TaskType? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<TaskFull> = fetchPage(
		"tasks/list", page, size,
		buildMap {
			minLevel?.let { put("min_level", it.toString()) }
			maxLevel?.let { put("max_level", it.toString()) }
			skill?.let { put("skill", it.queryValue()) }
			type?.let { put("type", it.queryValue()) }
		},
	)

	/** One task by code. */
	suspend fun get(code: String): TaskFull = fetch("tasks/list/$code")

	/** Browse task reward drop rates. */
	suspend fun getAllRewards(page: Int? = null, size: Int? = null): DataPage<DropRate> =
		fetchPage("tasks/rewards", page, size)

	/** One task reward drop rate by code. */
	suspend fun getReward(code: String): DropRate = fetch("tasks/rewards/$code")
}

/** Achievement catalog (`/achievements`). */
class AchievementsApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse achievements, optionally filtered by objective type. */
	suspend fun getAll(
		type: AchievementType? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<Achievement> = fetchPage(
		"achievements", page, size,
		buildMap {
			type?.let { put("type", it.queryValue()) }
		},
	)

	/** One achievement by code. */
	suspend fun get(code: String): Achievement = fetch("achievements/$code")
}

/** Effect catalog (`/effects`). */
class EffectsApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse all effects. */
	suspend fun getAll(page: Int? = null, size: Int? = null): DataPage<Effect> =
		fetchPage("effects", page, size)

	/** One effect by code. */
	suspend fun get(code: String): Effect = fetch("effects/$code")
}

/** Badge catalog (`/badges`). */
class BadgesApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse all badges. */
	suspend fun getAll(page: Int? = null, size: Int? = null): DataPage<Badge> =
		fetchPage("badges", page, size)

	/** One badge by code. */
	suspend fun get(code: String): Badge = fetch("badges/$code")
}

/** Skin catalog (`/skins`). */
class SkinsApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse all skins. */
	suspend fun getAll(page: Int? = null, size: Int? = null): DataPage<Skin> =
		fetchPage("skins", page, size)

	/** One skin by code. */
	suspend fun get(code: String): Skin = fetch("skins/$code")
}

/** Season rewards (`/season_rewards`). */
class SeasonRewardsApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse season rewards, optionally filtered by type. */
	suspend fun getAll(
		type: RewardType? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<SeasonReward> = fetchPage(
		"season_rewards", page, size,
		buildMap {
			type?.let { put("type", it.queryValue()) }
		},
	)

	/** Season rewards matching one code; this endpoint also returns a page. */
	suspend fun get(
		code: String,
		page: Int? = null,
		size: Int? = null,
	): DataPage<SeasonReward> = fetchPage("season_rewards/$code", page, size)
}

/** Public character data (`/characters/...`): get, stats, active, create, delete. */
class CharactersApi(
	http: GameApiHttp,
	private val snapshots: CharacterSnapshots? = null,
) : DocumentationApiBase(http) {

	/** One public character by name. */
	suspend fun get(name: String): Character =
		snapshots?.get(name) ?: fetch<Character>("characters/$name").also { snapshots?.put(it) }

	/**
	 * Re-read [name] live, bypassing the snapshot cache, and refresh the
	 * cache with the result. For recovering from a snapshot the game just
	 * proved stale (a move refused with 595/596): planning again from the
	 * same cached state would replay the same refusal.
	 */
	suspend fun refresh(name: String): Character =
		fetch<Character>("characters/$name").also { snapshots?.put(it) }

	/** Lifetime statistics for one character. */
	suspend fun stats(name: String): CharacterStats = fetch("characters/$name/stats")

	/** Browse currently active characters. */
	suspend fun active(page: Int? = null, size: Int? = null): DataPage<ActiveCharacter> =
		fetchPage("characters/active", page, size)

	/** Create a character. */
	suspend fun create(request: AddCharacter): Character =
		submit("characters/create", http.encode(request))

	/** Delete a character. */
	suspend fun delete(request: DeleteCharacter): Character =
		submit("characters/delete", http.encode(request))
}

/** Our account (`/my/...`): details, bank, pending items, rates, logs, characters, GE orders and history. */
class MyAccountApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Private details for the authenticated account. */
	suspend fun details(): MyAccountDetails = fetch("my/details")

	/** Bank capacity and gold balance. */
	suspend fun bank(): Bank = fetch("my/bank")

	/** Browse items stored in the bank. */
	suspend fun bankItems(
		itemCode: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<SimpleItem> = fetchPage(
		"my/bank/items", page, size,
		buildMap {
			itemCode?.let { put("item_code", it) }
		},
	)

	/** Browse pending item and gold deliveries. */
	suspend fun pendingItems(page: Int? = null, size: Int? = null): DataPage<PendingItem> =
		fetchPage("my/pending_items", page, size)

	/** Current account, data, action and simulation rate limits. */
	suspend fun rates(): RateLimitsData = fetch("my/rates")

	/** Browse action logs across all characters on the account. */
	suspend fun logs(page: Int? = null, size: Int? = null): DataPage<GameLog> =
		fetchPage("my/logs", page, size)

	/** Browse action logs for one character. */
	suspend fun logs(
		character: String,
		page: Int? = null,
		size: Int? = null,
	): DataPage<GameLog> = fetchPage("my/logs/$character", page, size)

	/** All characters on the authenticated account. */
	suspend fun myCharacters(): List<Character> = fetch("my/characters")

	/** Browse the account's Grand Exchange orders. */
	suspend fun grandExchangeOrders(
		code: String? = null,
		type: GEOrderType? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<GrandExchangeOrder> = fetchPage(
		"my/grandexchange/orders", page, size,
		buildMap {
			code?.let { put("code", it) }
			type?.let { put("type", it.queryValue()) }
		},
	)

	/** Browse the account's Grand Exchange history. */
	suspend fun grandExchangeHistory(
		id: String? = null,
		code: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<GrandExchangeOrderHistory> = fetchPage(
		"my/grandexchange/history", page, size,
		buildMap {
			id?.let { put("id", it) }
			code?.let { put("code", it) }
		},
	)

	/** Daily seasonal offerings for one character. */
	suspend fun offerings(character: String): CharacterSeasonalOfferings =
		fetch("my/$character/offerings")
}

/** Public Grand Exchange data (`/grandexchange/...`). */
class GrandExchangeApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse public Grand Exchange orders. */
	suspend fun orders(
		code: String? = null,
		account: String? = null,
		type: GEOrderType? = null,
		itemType: ItemType? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<GrandExchangeOrder> = fetchPage(
		"grandexchange/orders", page, size,
		buildMap {
			code?.let { put("code", it) }
			account?.let { put("account", it) }
			type?.let { put("type", it.queryValue()) }
			itemType?.let { put("item_type", it.queryValue()) }
		},
	)

	/** One Grand Exchange order by ID. */
	suspend fun getOrder(id: String): GrandExchangeOrder = fetch("grandexchange/orders/$id")

	/** Browse public Grand Exchange history for one item. */
	suspend fun history(
		code: String,
		account: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<GrandExchangeOrderHistory> = fetchPage(
		"grandexchange/history/$code", page, size,
		buildMap {
			account?.let { put("account", it) }
		},
	)
}

/** Character and account leaderboards (`/leaderboard/...`). */
class LeaderboardApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Browse the character leaderboard. */
	suspend fun characters(
		sort: CharacterLeaderboardType? = null,
		name: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<CharacterLeaderboard> = fetchPage(
		"leaderboard/characters", page, size,
		buildMap {
			sort?.let { put("sort", it.queryValue()) }
			name?.let { put("name", it) }
		},
	)

	/** Browse the account leaderboard. */
	suspend fun accounts(
		sort: AccountLeaderboardType? = null,
		name: String? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<AccountLeaderboard> = fetchPage(
		"leaderboard/accounts", page, size,
		buildMap {
			sort?.let { put("sort", it.queryValue()) }
			name?.let { put("name", it) }
		},
	)
}

/** Public account data (`/accounts/...`). */
class AccountsApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/** Public details for one account. */
	suspend fun get(account: String): AccountDetails = fetch("accounts/$account")

	/** All characters belonging to one account. */
	suspend fun characters(account: String): List<Character> = fetch("accounts/$account/characters")

	/** Browse one account's achievements and progress. */
	suspend fun achievements(
		account: String,
		type: AchievementType? = null,
		completed: Boolean? = null,
		page: Int? = null,
		size: Int? = null,
	): DataPage<AccountAchievement> = fetchPage(
		"accounts/$account/achievements", page, size,
		buildMap {
			type?.let { put("type", it.queryValue()) }
			completed?.let { put("completed", it.toString()) }
		},
	)
}

/** Meta endpoints: server details, token generation, combat simulation. */
class MetaApi(http: GameApiHttp) : DocumentationApiBase(http) {

	/**
	 * Current game server details. Also the clock-alignment read (roadmap #13):
	 * the answer's `server_time` is compared to the midpoint of this call to
	 * correct [GameApiHttp.clock] for the whole process.
	 */
	suspend fun server(): ServerStatus {
		val startedAt = http.clock.instant()
		val status = fetch<ServerStatus>("")
		http.clock.observe(Instant.parse(status.serverTime), startedAt, http.clock.instant())
		return status
	}

	/** Today's seasonal offerings rotation (resets at midnight UTC). */
	suspend fun dailyOfferings(): DailySeasonalOfferings = fetch("seasonal_offerings")

	/** Generate an API token from account credentials (HTTP Basic auth, no body). */
	suspend fun token(username: String, password: String): TokenResponse =
		http.postBasicAuth("token", username, password)

	/** Simulate fights for a party and monster. */
	suspend fun simulateFight(request: CombatSimulationRequest): CombatSimulationData =
		submit("simulation/fight", http.encode(request))
}
