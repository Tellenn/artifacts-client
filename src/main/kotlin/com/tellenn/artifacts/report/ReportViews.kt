package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.event.ActiveEvent
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.pilot.CharacterRole
import java.time.Instant

/**
 * The report API's view objects (roadmap #6) — exactly what the front-end
 * sees, one DTO per endpoint concern, deliberately decoupled from the
 * domain models. GET-only: Jackson serializes them, nothing deserializes.
 */

/** `GET /report/status` — the crew and its loops: who runs, who idles. */
data class CrewStatus(
	val characters: List<LoopStatus>,
)

/** One crew member's loop state. */
data class LoopStatus(
	val name: String,
	/** The roster role, e.g. "MINER". */
	val role: String,
	val loopRunning: Boolean,
	/** What the character is working toward right now (roadmap #23), e.g. "Je récolte copper pour Renoir (0/80)". */
	val objective: String,
)

/**
 * `GET /report/objectives` — what one crew member is working toward (roadmap
 * #23), derived live: no upstream object, no Mongo document.
 */
data class CharacterObjectiveView(
	val character: String,
	/** "MANUAL", "WORK", "RAID", "EVENT", "JOB", "ERROR" or "IDLE" (priority order). */
	val kind: String,
	/** One short human label, e.g. "Je récolte copper pour Renoir (0/80)". */
	val label: String,
	/** When the label was set; null for the idle fallback. */
	val updatedAt: Instant?,
)

/** `GET /report/queue` — the shared work pool (#4): chunks, locks and progress. */
data class WorkChunkView(
	val id: Long,
	val requester: String,
	val itemCode: String,
	val quantity: Int,
	/** The final item this material serves (the top-level craft), null when unknown. */
	val goal: String?,
	/** Units the claimer banked so far — live progress. */
	val banked: Int,
	/** Units the claimer carries right now (a display estimate, never completion). */
	val carried: Int,
	/** "OPEN" or "LOCKED". */
	val state: String,
	/** The lock: the gatherer working this chunk, null while open. */
	val claimedBy: String?,
)

/**
 * `GET /report/queue/progress` — one material need's cumulative progress (#4):
 * what the pool delivered for it against what still stands, so the front shows
 * an advancement ("80/240") and not only the remaining total.
 */
data class WorkProgressView(
	val requester: String,
	val itemCode: String,
	/** The final item this material serves (the top-level craft), null when unknown. */
	val goal: String?,
	/** Units banked through the pool so far, completed chunks included. */
	val delivered: Int,
	/** Units still queued for the need (open + locked, minus their banked progress). */
	val remaining: Int,
	/** [delivered] + [remaining]: the need's demand as far as the pool can read it. */
	val total: Int,
	/** When the need last moved: queued, claimed or banked. */
	val updatedAt: Instant,
)

/** `GET /report/characters` — one crew member's live data (a fresh game read). */
data class CharacterStatus(
	val name: String,
	val role: String,
	val level: Int,
	val hp: Int,
	val maxHp: Int,
	val x: Int,
	val y: Int,
	val layer: String,
	val gold: Int,
	val wisdom: Int,
	val task: String,
	val taskType: String,
	val taskProgress: Int,
	val taskTotal: Int,
	val inventory: List<InventorySlotView>,
	/** The character's gathering and crafting skill levels, by wire name. */
	val skills: Map<String, Int>,
) {
	companion object {
		/** The view of one live [character] playing [role]. */
		fun from(role: CharacterRole, character: Character) = CharacterStatus(
			name = character.name,
			role = role.name,
			level = character.level,
			hp = character.hp,
			maxHp = character.maxHp,
			x = character.x,
			y = character.y,
			layer = character.layer.name,
			gold = character.gold,
			wisdom = character.wisdom,
			task = character.task,
			taskType = character.taskType,
			taskProgress = character.taskProgress,
			taskTotal = character.taskTotal,
			inventory = character.inventory.map { InventorySlotView(it.slot, it.code, it.quantity) },
			skills = mapOf(
				"mining" to character.miningLevel,
				"woodcutting" to character.woodcuttingLevel,
				"fishing" to character.fishingLevel,
				"alchemy" to character.alchemyLevel,
				"weaponcrafting" to character.weaponcraftingLevel,
				"gearcrafting" to character.gearcraftingLevel,
				"jewelrycrafting" to character.jewelrycraftingLevel,
				"cooking" to character.cookingLevel,
			),
		)
	}
}

/** One occupied inventory slot. */
data class InventorySlotView(
	val slot: Int,
	val code: String,
	val quantity: Int,
)

/** `GET /report/bank` — one stack in the shared bank. */
data class BankItemView(
	val code: String,
	val quantity: Int,
)

/** `GET /report/bank` — the shared bank's contents and its gold balance. */
data class BankReportView(
	val gold: Int,
	/** The stacks, biggest first. */
	val items: List<BankItemView>,
)

/** `GET /report/merchant-items` — one page of NPC item listings (#11), for the manual buy flow. */
data class MerchantItemsView(
	val items: List<MerchantItemView>,
	val total: Int,
	val page: Int,
	val size: Int,
	val pages: Int,
)

/** One NPC listing: what [npc] sells or buys [code] for, in which [currency]. */
data class MerchantItemView(
	val code: String,
	val npc: String,
	val currency: String,
	val buyPrice: Int?,
	val sellPrice: Int?,
)

/** `GET /report/events` — the recent persisted feed plus the derived live view. */
data class WorldEventsReport(
	val events: List<WorldEventView>,
	val activeEvents: List<ActiveEventView>,
)

/** One persisted notification; [payload] is the raw JSON text of its `data`. */
data class WorldEventView(
	val type: String,
	val payload: String,
	val receivedAt: Instant,
)

/** `GET /report/history` — one recorded character activity (an account log). */
data class ActivityView(
	val character: String,
	/** The action type, e.g. "gathering" or "deposit_item". */
	val type: String,
	val description: String,
	/** When the game recorded it (ISO-8601, upstream). */
	val createdAt: String,
	/** When our listener stored it. */
	val receivedAt: Instant,
)

/** `GET /report/errors` — one persisted API failure, with everything known about it. */
data class ApiErrorView(
	val occurredAt: Instant,
	val method: String,
	val path: String,
	val params: Map<String, String>,
	/** HTTP status; null when no response arrived (network failure). */
	val statusCode: Int?,
	val errorCode: Int?,
	val message: String?,
	val errorData: String?,
	val requestBody: String?,
	val responseBody: String?,
	val character: String?,
	val exception: String?,
	val stackTrace: String?,
)

/** One active world event and the map coordinates the report front-end needs. */
data class ActiveEventView(
	val name: String,
	val code: String,
	val map: ActiveEventMapView,
	val previousMap: ActiveEventMapView,
	val duration: Int,
	val expiration: String,
	val createdAt: String,
) {
	companion object {
		fun from(event: ActiveEvent) = ActiveEventView(
			name = event.name,
			code = event.code,
			map = ActiveEventMapView.from(event.map),
			previousMap = ActiveEventMapView.from(event.previousMap),
			duration = event.duration,
			expiration = event.expiration,
			createdAt = event.createdAt,
		)
	}
}

/** Map reference embedded in an [ActiveEventView]. */
data class ActiveEventMapView(
	val mapId: Int,
	val x: Int,
	val y: Int,
	val layer: String,
	val skin: String,
) {
	companion object {
		fun from(map: GameMap) = ActiveEventMapView(
			mapId = map.mapId,
			x = map.x,
			y = map.y,
			layer = map.layer.name,
			skin = map.skin,
		)
	}
}

/** `GET /report/raids` — the raid run in progress, if any (#9). */
data class RaidReportView(
	/** The armed run; null when the trio is on its normal jobs. */
	val run: RaidRunView?,
)

/** One armed raid run, as the front-end sees it. */
data class RaidRunView(
	/** The raid's code, e.g. "god_of_the_sun". */
	val raid: String,
	val raidName: String,
	/** The raid boss's code, e.g. "sonnengott". */
	val boss: String,
	val bossName: String,
	val bossLevel: Int,
	/** "PREPARING", "FIGHTING", "RESTING" or "DONE". */
	val phase: String,
	/** The fighter leading the fights. */
	val leader: String,
	val participants: List<String>,
	/** Participants that reached the raid map, geared and healed. */
	val ready: List<String>,
	/** Participants rested since the last fight. */
	val rested: List<String>,
	/** Fights led so far in this run. */
	val fights: Int,
	val armedAt: Instant,
	val target: RaidMapView,
	/** The gate's potion plan per character (empty when none was needed). */
	val potions: Map<String, List<RaidPotionView>>,
)

/** The raid map the trio gathers on. */
data class RaidMapView(
	val mapId: Int,
	val x: Int,
	val y: Int,
)

/** One potion stack the survival gate planned for a character. */
data class RaidPotionView(
	val code: String,
	val quantity: Int,
)

/**
 * `GET /report/rate-limit` - the header's allowance indicator (roadmap #24):
 * the last observed snapshot, its age and whether it is stale. `available`
 * false means nothing was ever observed; the windows are then empty.
 */
data class RateLimitView(
	val available: Boolean,
	/** "OBSERVED_HEADERS" (any game response) or "ACCOUNT_RATES" (the fallback read); null when unavailable. */
	val source: String?,
	val observedAt: String?,
	/** How old the snapshot is, in seconds, on the server clock. */
	val ageSeconds: Long,
	/** Older than the refresh interval: still real, just old. */
	val stale: Boolean,
	val windows: List<RateLimitWindowView>,
)

/** One throttling window of the header indicator. */
data class RateLimitWindowView(
	/** "second", "minute", "hour" or "day". */
	val window: String,
	val limit: Int,
	val remaining: Int,
	val resetAt: String,
	/** max(0, resetAt - now): the countdown, independent of the browser's clock. */
	val resetInSeconds: Long,
)
