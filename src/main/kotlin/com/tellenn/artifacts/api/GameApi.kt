package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.actions.BankActionsApi
import com.tellenn.artifacts.catalog.CatalogCache
import com.tellenn.artifacts.api.actions.CharacterActionsApi
import com.tellenn.artifacts.api.actions.GiveActionsApi
import com.tellenn.artifacts.api.actions.GrandExchangeActionsApi
import com.tellenn.artifacts.api.actions.NpcActionsApi
import com.tellenn.artifacts.api.actions.TaskActionsApi
import com.tellenn.artifacts.api.documentation.AccountsApi
import com.tellenn.artifacts.api.documentation.AchievementsApi
import com.tellenn.artifacts.api.documentation.BadgesApi
import com.tellenn.artifacts.api.documentation.CharactersApi
import com.tellenn.artifacts.api.documentation.EffectsApi
import com.tellenn.artifacts.api.documentation.EventsApi
import com.tellenn.artifacts.api.documentation.GrandExchangeApi
import com.tellenn.artifacts.api.documentation.ItemsApi
import com.tellenn.artifacts.api.documentation.LeaderboardApi
import com.tellenn.artifacts.api.documentation.MapsApi
import com.tellenn.artifacts.api.documentation.MetaApi
import com.tellenn.artifacts.api.documentation.MonstersApi
import com.tellenn.artifacts.api.documentation.MyAccountApi
import com.tellenn.artifacts.api.documentation.NpcsApi
import com.tellenn.artifacts.api.documentation.RaidsApi
import com.tellenn.artifacts.api.documentation.ResourcesApi
import com.tellenn.artifacts.api.documentation.SeasonRewardsApi
import com.tellenn.artifacts.api.documentation.SkinsApi
import com.tellenn.artifacts.api.documentation.TasksApi
import java.time.Instant

/**
 * Entry point for the whole game API client: one instance wires the HTTP base,
 * the per-character timegates and every concrete API on top of the two layers.
 *
 *  - [actions]: cooldown-gated `/my/{name}/action/...` calls.
 *  - [docs]: free reference/data reads.
 *
 * Example: `gameApi.actions.characters.move("hero", 5, 6)`
 */
class GameApi internal constructor(
	private val http: GameApiHttp,
	private val timegates: CharacterTimegates,
	private val ownsHttp: Boolean,
	catalog: CatalogCache? = null,
	snapshots: CharacterSnapshots? = null,
) : AutoCloseable {

	/**
	 * One [ServerClock] shared by the HTTP pacer and the per-character
	 * timegates: a single alignment to the game server's clock (roadmap #13).
	 */
	private constructor(
		clock: ServerClock,
		config: GameApiConfig,
		errorRecorder: ApiErrorRecorder = ApiErrorRecorder.NONE,
		interrupts: InterruptFlag = InterruptFlag(),
		metrics: ApiCallMetrics = ApiCallMetrics.NONE,
		catalog: CatalogCache? = null,
		snapshots: CharacterSnapshots? = null,
		tracker: RateLimitTracker = RateLimitTracker(),
	) : this(
		GameApiHttp(
			config,
			errorRecorder = errorRecorder,
			metrics = metrics,
			clock = clock,
			actionOutcomes = snapshots ?: ActionOutcomeListener.NONE,
			tracker = tracker,
		),
		CharacterTimegates(clock = clock, safetyMargin = config.cooldownSafetyMargin, interrupts = interrupts),
		ownsHttp = true,
		catalog = catalog,
		snapshots = snapshots,
	)

	constructor(config: GameApiConfig) : this(ServerClock(), config)

	/** Production wiring: failed calls are persisted through [errorRecorder]. */
	constructor(config: GameApiConfig, errorRecorder: ApiErrorRecorder) : this(ServerClock(), config, errorRecorder)

	/** Production wiring with the shared interrupt flag the group-up coordinator sets, call metrics and the shared clock/allowance state. */
	constructor(
		config: GameApiConfig,
		errorRecorder: ApiErrorRecorder,
		interrupts: InterruptFlag,
		metrics: ApiCallMetrics,
		catalog: CatalogCache? = null,
		snapshots: CharacterSnapshots? = null,
		clock: ServerClock = ServerClock(),
		tracker: RateLimitTracker = RateLimitTracker(),
	) : this(clock, config, errorRecorder, interrupts, metrics, catalog, snapshots, tracker)

	/** Alternate wiring (e.g. tests with a mock transport): the HTTP base is owned by the caller. */
	constructor(config: GameApiConfig, http: GameApiHttp, interrupts: InterruptFlag = InterruptFlag()) : this(
		http,
		CharacterTimegates(safetyMargin = config.cooldownSafetyMargin, interrupts = interrupts),
		ownsHttp = false,
	)

	val actions: Actions = Actions(http, timegates)
	val docs: Documentation = Documentation(http, catalog, snapshots)

	/** Records a cooldown the timegates did not observe (e.g. a team fight's participants). */
	fun recordCooldown(name: String, until: Instant) = timegates.markReadyAt(name, until)

	/** When [name]'s next action may run; null if it never acted. For reporting and tests. */
	fun readyAt(name: String): Instant? = timegates.readyAt(name)

	override fun close() {
		if (ownsHttp) http.close()
	}

	/** The action APIs — every call is time-gated per character. */
	class Actions internal constructor(
		http: GameApiHttp,
		timegates: CharacterTimegates,
	) {
		val characters = CharacterActionsApi(http, timegates)
		val bank = BankActionsApi(http, timegates)
		val npc = NpcActionsApi(http, timegates)
		val grandExchange = GrandExchangeActionsApi(http, timegates)
		val tasks = TaskActionsApi(http, timegates)
		val give = GiveActionsApi(http, timegates)
	}

	/** The documentation APIs — reference data and reads, no gating. */
	class Documentation internal constructor(
		http: GameApiHttp,
		catalog: CatalogCache? = null,
		snapshots: CharacterSnapshots? = null,
	) {
		val items = ItemsApi(http, catalog)
		val monsters = MonstersApi(http, catalog)
		val resources = ResourcesApi(http, catalog)
		val maps = MapsApi(http)
		val npcs = NpcsApi(http, catalog)
		val events = EventsApi(http)
		val raids = RaidsApi(http)
		val tasks = TasksApi(http)
		val achievements = AchievementsApi(http)
		val effects = EffectsApi(http)
		val badges = BadgesApi(http)
		val skins = SkinsApi(http)
		val seasonRewards = SeasonRewardsApi(http)
		val characters = CharactersApi(http, snapshots)
		val account = MyAccountApi(http)
		val grandExchange = GrandExchangeApi(http)
		val leaderboard = LeaderboardApi(http)
		val accounts = AccountsApi(http)
		val meta = MetaApi(http)
	}
}
