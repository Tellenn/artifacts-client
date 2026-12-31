package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiException
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.GameError
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.PassInterrupted
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.combat.CharacterFight
import com.tellenn.artifacts.api.model.combat.CharacterMultiFightResult
import com.tellenn.artifacts.api.model.combat.FightActionData
import com.tellenn.artifacts.api.model.combat.FightResult
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.map.MapAccess
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.action.ItemActionRequest
import com.tellenn.artifacts.api.model.action.UseItemActionData
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.InventorySlot
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.task.Rewards
import com.tellenn.artifacts.api.model.task.Task
import com.tellenn.artifacts.api.model.task.TaskActionData
import com.tellenn.artifacts.api.model.task.TaskCancelledActionData
import com.tellenn.artifacts.api.model.task.TaskType
import com.tellenn.artifacts.api.model.bank.BankGoldActionData
import com.tellenn.artifacts.api.model.bank.BankItemActionData
import com.tellenn.artifacts.api.model.bank.Gold
import com.tellenn.artifacts.api.model.action.RestActionData
import com.tellenn.artifacts.api.model.action.MoveActionData
import com.tellenn.artifacts.api.model.task.RewardActionData
import com.tellenn.artifacts.support.PassthroughBankState
import com.tellenn.artifacts.support.emptyWorld
import com.tellenn.artifacts.support.sampleCharacter
import com.tellenn.artifacts.engine.ChunkState
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.pilot.jobs.CrewHelpGuard
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TaskManagementServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val start = tile(0, 0, 1, "Start", "grass")
	private val master = tile(5, 0, 4, "Tasks master", "tasks_master")
	private val monsterTile = tile(10, 0, 5, "Monster spot", "monster")
	private val bank = tile(4, 5, 271, "Bank", "bank")

	/** A task handed out by a scripted `task/new`. */
	private data class ScriptedTask(val code: String, val type: TaskType, val total: Int)

	private val chicken = monster("chicken", "Chicken", hp = 10, attackFire = 1)

	/**
	 * A scripted [GameApi] for one fighter pass. The moves happen in
	 * [moveTargets] order, `task/new` hands out [drawTasks] in order, fights
	 * drop the character to the HP in [fightHp] (progressing the task), and
	 * the monster catalog serves [monsters]. The battle sim gate runs the
	 * REAL engine, so the scripted monster stats decide the gate's verdict.
	 *
	 * [bankItems] is the account bank's starting stock (the doctrine's
	 * exchange gate reads it); [exchangeReward] what `task/exchange` draws,
	 * described by [rewardCatalog] (the entries the gold-shape check reads).
	 */
	private fun script(
		moveTargets: List<GameMap>,
		drawTasks: List<ScriptedTask>,
		fightHp: List<Int>,
		monsters: Map<String, Monster>,
		interrupts: InterruptFlag = InterruptFlag(),
		onFight: (Int) -> Unit = {},
		bankItems: Map<String, Int> = emptyMap(),
		exchangeReward: SimpleItem? = null,
		rewardCatalog: Map<String, Item> = emptyMap(),
	): Pair<TaskManagementService, MutableList<String>> {
		// The sim gate fetches concurrently, so the request log is written from several
		// coroutines: a plain mutable list loses entries (flaky exact-chain assertions).
		val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
		var moves = 0
		var draws = 0
		var fights = 0
		var gold = 0
		var active: ScriptedTask? = null
		val bankStock = bankItems.toMutableMap()
		val bag = mutableMapOf<String, Int>()
		fun snapshot(at: GameMap, task: ScriptedTask? = active, progress: Int = fights) =
			cloud(at = at, task = task, progress = progress, gold = gold, bag = bag.toMap())
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path
			when {
				path == "characters/Cloud" -> respond(
					envelope(Character.serializer(), cloud(at = start, bag = bag.toMap())),
				)

				// Equip-for-task's re-checks: the live bank, so no gear trip unless it holds one.
				path == "my/bank/items" -> respond(
					json.encodeToString(
						DataPage.serializer(SimpleItem.serializer()),
						DataPage(
							data = bankStock.entries.map { SimpleItem(it.key, it.value) },
							total = bankStock.size,
							page = 1,
							size = 100,
							pages = 1,
						),
					),
				)

				path.startsWith("items/") -> {
					// The gear re-check reads every banked code; the coin is
					// the live currency shape (pinned from /items): no slot.
					val code = path.removePrefix("items/")
					val found = rewardCatalog[code] ?: if (code == TaskService.TASKS_COIN) tasksCoin else null
						?: error("unexpected item: $code")
					respond(envelope(Item.serializer(), found))
				}

				path == "maps" -> when {
					request.url.parameters["content_type"] == "tasks_master" -> {
						assertEquals(
							"monsters",
							request.url.parameters["content_code"],
							"task actions must target the monsters tasks master",
						)
						respond(page(master))
					}

					request.url.parameters["content_type"] == "bank" -> respond(page(bank))

					request.url.parameters["content_code"] != null -> respond(page(monsterTile))

					else -> error("unexpected maps query: ${request.url.parameters}")
				}

				path == "my/Cloud/action/move" -> {
					val target = moveTargets[moves]
					moves++
					respond(
						envelope(
							MoveActionData.serializer(),
							MoveActionData(
								cooldown = cooldown(),
								destination = target,
								path = emptyList(),
								character = snapshot(at = target),
							),
						),
					)
				}

				path == "my/Cloud/action/task/new" -> {
					val drawn = drawTasks[draws]
					draws++
					active = drawn
					respond(
						envelope(
							TaskActionData.serializer(),
							TaskActionData(
								cooldown = cooldown(),
								task = Task(
									code = drawn.code,
									type = drawn.type,
									total = drawn.total,
									rewards = Rewards(gold = 50),
								),
								character = cloud(at = master, task = drawn),
							),
						),
					)
				}

				path == "my/Cloud/action/task/cancel" -> {
					active = null
					respond(
						envelope(
							TaskCancelledActionData.serializer(),
							TaskCancelledActionData(cooldown = cooldown(), character = cloud(at = master)),
						),
					)
				}

				path == "my/Cloud/action/fight" -> {
					fights++
					onFight(fights)
					val hp = fightHp[fights - 1]
					respond(
						envelope(
							FightActionData.serializer(),
							FightActionData(
								cooldown = cooldown(),
								fight = CharacterFight(
									result = FightResult.WIN,
									turns = 1,
									opponent = active?.code ?: error("fight without an active task"),
									logs = emptyList(),
									characters = listOf(
										CharacterMultiFightResult(
											characterName = "Cloud",
											xp = 5,
											gold = 0,
											drops = emptyList(),
											finalHp = hp,
										),
									),
								),
								characters = listOf(cloud(at = monsterTile, task = active, progress = fights, hp = hp)),
							),
						),
					)
				}

				path == "my/Cloud/action/rest" -> respond(
					envelope(
						RestActionData.serializer(),
						RestActionData(
							cooldown = cooldown(),
							hpRestored = 60,
							character = cloud(at = monsterTile, task = active, progress = fights),
						),
					),
				)

				path == "my/Cloud/action/task/complete" -> {
					active = null
					gold += 50
					respond(
						envelope(
							RewardActionData.serializer(),
							RewardActionData(
								cooldown = cooldown(),
								rewards = Rewards(gold = 50),
								character = cloud(at = master, gold = gold),
							),
						),
					)
				}

				path == "my/Cloud/action/task/exchange" -> {
					val reward = exchangeReward ?: error("unexpected exchange")
					bag.merge(TaskService.TASKS_COIN, -TaskService.EXCHANGE_COST, Int::plus)
					bag.merge(reward.code, reward.quantity, Int::plus)
					respond(
						envelope(
							RewardActionData.serializer(),
							RewardActionData(
								cooldown = cooldown(),
								rewards = Rewards(items = listOf(reward)),
								character = cloud(at = master, gold = gold, bag = bag.toMap()),
							),
						),
					)
				}

				path == "my/Cloud/action/use" -> {
					val used = json.decodeFromString(ItemActionRequest.serializer(), (request.body as TextContent).text)
					bag.merge(used.code, -used.quantity, Int::plus)
					val item = rewardCatalog.getValue(used.code)
					gold += used.quantity * item.effects.filter { it.code == "gold" }.sumOf { it.value }
					respond(
						envelope(
							UseItemActionData.serializer(),
							UseItemActionData(cooldown = cooldown(), item = item, character = snapshot(at = master)),
						),
					)
				}

				path == "my/Cloud/action/bank/withdraw/item" -> {
					json.decodeFromString(ListSerializer(SimpleItem.serializer()), (request.body as TextContent).text)
						.forEach { withdrawn ->
							bankStock.merge(withdrawn.code, -withdrawn.quantity, Int::plus)
							bag.merge(withdrawn.code, withdrawn.quantity, Int::plus)
						}
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(
								cooldown = cooldown(),
								items = emptyList(),
								bank = emptyList(),
								character = snapshot(at = bank),
							),
						),
					)
				}

				path == "my/Cloud/action/bank/deposit/item" -> {
					json.decodeFromString(ListSerializer(SimpleItem.serializer()), (request.body as TextContent).text)
						.forEach { deposited ->
							bag.merge(deposited.code, -deposited.quantity, Int::plus)
							bankStock.merge(deposited.code, deposited.quantity, Int::plus)
						}
					respond(
						envelope(
							BankItemActionData.serializer(),
							BankItemActionData(
								cooldown = cooldown(),
								items = emptyList(),
								bank = emptyList(),
								character = snapshot(at = bank),
							),
						),
					)
				}

				path == "my/Cloud/action/bank/deposit/gold" -> {
					gold = 0
					respond(
						envelope(
							BankGoldActionData.serializer(),
							BankGoldActionData(
								cooldown = cooldown(),
								bank = Gold(quantity = 50),
								character = cloud(at = bank),
							),
						),
					)
				}

				path.startsWith("monsters/") -> {
					val code = path.removePrefix("monsters/")
					respond(envelope(Monster.serializer(), monsters[code] ?: error("unexpected monster: $code")))
				}

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		val gameApi = GameApi(GameApiConfig(), http, interrupts)
		val movement = MovementService(gameApi, emptyWorld())
		val bankService = BankService(gameApi, PassthroughBankState(gameApi))
		val taskGear = TaskGearService(gameApi, movement, bankService, EquipmentService(gameApi))
		val service = TaskManagementService(
			gameApi,
			movement,
			TaskService(gameApi),
			CombatService(gameApi, movement),
			taskGear,
			ConsumableStockService(bankService, movement, ConsumableCatalog.Empty, MaterialCostEstimator(gameApi), emptyWorld(), CraftService(gameApi)),
			bankService,
			TaskExchangeService(gameApi, movement, bankService, TaskService(gameApi)),
		)
		return service to requests
	}

	@Test
	fun `a taskless fighter picks a task, simulates it, fights it out, completes and banks`() = runTest {
		val (service, requests) = script(
			moveTargets = listOf(master, monsterTile, master, bank),
			drawTasks = listOf(ScriptedTask("chicken", TaskType.MONSTERS, 3)),
			fightHp = listOf(70, 70, 70),
			monsters = mapOf("chicken" to chicken),
		)

		val after = service.work(cloud(at = start))

		assertEquals(
			listOf(
				// no task: walk to the tasks master and accept one
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/new",
				// the fight-gear re-check reads the task monster, then the bank
				"monsters/chicken",
				"my/bank/items",
				"my/bank/items",
				// the sim gate: fresh character data + the task monster, no fight yet
				"characters/Cloud",
				"monsters/chicken",
				// the fights (70 HP stays above the 55% rest gate)
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/fight",
				"my/Cloud/action/fight",
				"my/Cloud/action/fight",
				// collect the reward, then bank it
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/complete",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/bank/deposit/gold",
				// the exchange gate reads the bank: no coins, no exchange
				"my/bank/items",
			),
			requests.simFetchOrderCanonical(),
			"the pass must be: task, sim gate, fights, complete, bank",
		)
		assertEquals(bank.mapId, after.mapId, "the pass ends parked at the bank")
	}

	@Test
	fun `a fighter under 55 percent HP rests before every next fight`() = runTest {
		val (service, requests) = script(
			moveTargets = listOf(master, monsterTile, master, bank),
			drawTasks = listOf(ScriptedTask("chicken", TaskType.MONSTERS, 3)),
			fightHp = listOf(40, 40, 40),
			monsters = mapOf("chicken" to chicken),
		)

		val after = service.work(cloud(at = start))

		assertEquals(
			listOf(
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/new",
				"monsters/chicken",
				"my/bank/items",
				"my/bank/items",
				"characters/Cloud",
				"monsters/chicken",
				"maps",
				"my/Cloud/action/move",
				// wounded after every fight: rest, fight, rest, fight, fight
				"my/Cloud/action/fight",
				"my/Cloud/action/rest",
				"my/Cloud/action/fight",
				"my/Cloud/action/rest",
				"my/Cloud/action/fight",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/complete",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/bank/deposit/gold",
				// the exchange gate reads the bank: no coins, no exchange
				"my/bank/items",
			),
			requests.simFetchOrderCanonical(),
			"the 40 HP fights must each be preceded by a rest (the last fight ends the task, no rest after)",
		)
		assertEquals(bank.mapId, after.mapId)
	}

	@Test
	fun `a training step fights once and keeps the task`() = runTest {
		val (service, requests) = script(
			moveTargets = listOf(master, monsterTile),
			drawTasks = listOf(ScriptedTask("chicken", TaskType.MONSTERS, 3)),
			fightHp = listOf(70),
			monsters = mapOf("chicken" to chicken),
		)

		val after = service.train(cloud(at = start))

		assertEquals(1, requests.count { it == "my/Cloud/action/fight" }, "one kill per training pass")
		assertEquals(0, requests.count { it == "my/Cloud/action/task/complete" }, "the task is kept for the next pass")
		assertEquals("chicken", after.task)
		assertEquals(1, after.taskProgress, "the kill counted")
	}

	@Test
	fun `an items task is canceled and redrawn, then the monsters task is fought`() = runTest {
		val (service, requests) = script(
			moveTargets = listOf(master, monsterTile, master, bank),
			drawTasks = listOf(
				ScriptedTask("copper_ore", TaskType.ITEMS, 5),
				ScriptedTask("chicken", TaskType.MONSTERS, 1),
			),
			fightHp = listOf(100),
			monsters = mapOf("chicken" to chicken),
		)

		val after = service.work(cloud(at = start))

		assertEquals(
			listOf(
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/new",
				// not the fighter's task: cancel and redraw (still parked at the master)
				"maps",
				"my/Cloud/action/task/cancel",
				"my/Cloud/action/task/new",
				// the redrawn monsters task triggers the fight-gear re-check
				"monsters/chicken",
				"my/bank/items",
				"my/bank/items",
				// the redrawn task passes the sim gate and is fought
				"characters/Cloud",
				"monsters/chicken",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/fight",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/complete",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/bank/deposit/gold",
				// the exchange gate reads the bank: no coins, no exchange
				"my/bank/items",
			),
			requests.simFetchOrderCanonical(),
			"the items task must be canceled without any sim gate or fight — only the monsters task is fought",
		)
		assertEquals(bank.mapId, after.mapId)
	}

	@Test
	fun `three unfightable draws end the pass with the last task kept`() = runTest {
		val (service, requests) = script(
			moveTargets = listOf(master),
			drawTasks = listOf(
				ScriptedTask("copper_ore", TaskType.ITEMS, 5),
				ScriptedTask("ash_wood", TaskType.ITEMS, 7),
				ScriptedTask("sunflower", TaskType.ITEMS, 4),
			),
			fightHp = emptyList(),
			monsters = emptyMap(),
		)

		val after = service.work(cloud(at = start))

		assertEquals(
			listOf(
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/new",
				"maps",
				"my/Cloud/action/task/cancel",
				"my/Cloud/action/task/new",
				"maps",
				"my/Cloud/action/task/cancel",
				"my/Cloud/action/task/new",
			),
			requests.simFetchOrderCanonical(),
			"three draws, two cancel-redraws, no fight and no banking",
		)
		assertEquals(TaskType.ITEMS.wireName, after.taskType, "the last task is kept for the next pass")
		assertEquals("sunflower", after.task)
	}

	@Test
	fun `a cancel missing its tasks coin withdraws one from the bank and retries`() = runTest {
		val tasks = mock(TaskService::class.java)
		val bankService = mock(BankService::class.java)
		val movement = mock(MovementService::class.java)
		val service = TaskManagementService(mock(), movement, tasks, mock(), mock(), mock(), bankService, mock())

		val empty = sampleCharacter(name = "Renoir")
		val atBank = empty.copy(mapId = bank.mapId)
		val withCoin = empty.copy(inventory = listOf(InventorySlot(slot = 0, code = "tasks_coin", quantity = 1)))
		val atMaster = withCoin.copy(mapId = master.mapId)
		val cancelled = atMaster.copy(task = "")

		doReturn(mapOf("tasks_coin" to 1)).`when`(bankService).contents()
		doReturn(atBank).`when`(movement).moveToNearestAvailableBank(empty)
		doReturn(withCoin).`when`(bankService).withdraw(atBank, listOf(SimpleItem("tasks_coin", 1)))
		doReturn(atMaster).`when`(movement).moveToNearest(withCoin, MapContentType.TASKS_MASTER, "monsters")
		doThrow(GameApiException(478, GameError(478, "Missing required item(s)."))).`when`(tasks).cancel(empty)
		doReturn(cancelled).`when`(tasks).cancel(atMaster)

		assertEquals(cancelled, service.cancelTask(empty))	}

	@Test
	fun `a despawned task monster is re-walked and fought instead of failing the pass`() = runTest {
		val movement = mock(MovementService::class.java)
		val combat = mock(CombatService::class.java)
		val service = TaskManagementService(mock(), movement, mock(), combat, mock(), mock(), mock(), mock())

		val atStart = sampleCharacter(name = "Cloud").copy(
			task = "chicken",
			taskType = "monsters",
			taskProgress = 0,
			taskTotal = 2,
			hp = 100,
			maxHp = 100,
		)
		val atMonster = atStart.copy(mapId = monsterTile.mapId)
		val progressed = atMonster.copy(taskProgress = 1)
		val done = progressed.copy(taskProgress = 2)

		doReturn(monsterTile).`when`(movement).nearestTile(atStart, null, "chicken")
		doReturn(atMonster).`when`(movement).moveTo(atStart, monsterTile)
		// The scripted fighter is always healthy: recovery is the identity.
		doAnswer { it.getArgument<Character>(0) }.`when`(combat).restIfWounded(anyValue())
		doThrow(GameApiException(598, GameError(598, "Monster not found on this map.")))
			.doReturn(progressed)
			.`when`(combat).fightAt(atMonster, monsterTile)
		doReturn(progressed).`when`(movement).moveToNearest(atMonster, "chicken")
		doReturn(done).`when`(combat).fightAt(progressed, monsterTile)

		assertEquals(done, service.fightTask(atStart))
	}

	@Test
	fun `a bag that fills mid-task is banked before the next fight`() = runTest {
		val movement = mock(MovementService::class.java)
		val combat = mock(CombatService::class.java)
		val bankService = mock(BankService::class.java)
		val service = TaskManagementService(mock(), movement, mock(), combat, mock(), mock(), bankService, mock())

		// A full bag at the unload threshold: 20 units of a 20-unit bag.
		val fullBag = listOf(InventorySlot(slot = 0, code = "chicken_wing", quantity = 20))
		val atStart = sampleCharacter(name = "Cloud", inventory = fullBag).copy(
			task = "chicken",
			taskType = "monsters",
			taskProgress = 0,
			taskTotal = 2,
			hp = 100,
			maxHp = 100,
		)
		val atMonster = atStart.copy(mapId = monsterTile.mapId)
		val atBank = atStart.copy(mapId = bank.mapId)
		val emptiedAtBank = atBank.copy(inventory = emptyList())
		val backAtMonster = atMonster.copy(inventory = emptyList())
		val progressed = backAtMonster.copy(taskProgress = 1)
		val done = progressed.copy(taskProgress = 2)

		doReturn(monsterTile).`when`(movement).nearestTile(atStart, null, "chicken")
		doReturn(atMonster).`when`(movement).moveTo(atStart, monsterTile)
		// The scripted fighter is always healthy: recovery is the identity.
		doAnswer { it.getArgument<Character>(0) }.`when`(combat).restIfWounded(anyValue())
		doReturn(atBank).`when`(movement).moveToNearestAvailableBank(atMonster)
		doReturn(emptiedAtBank).`when`(bankService).depositAll(atBank)
		doReturn(backAtMonster).`when`(movement).moveToNearest(emptiedAtBank, "chicken")
		// The live symptom: the game refuses a fight on a full bag.
		doThrow(GameApiException(497, GameError(497, "The character's inventory is full.")))
			.`when`(combat).fightAt(atMonster, monsterTile)
		doReturn(progressed).`when`(combat).fightAt(backAtMonster, monsterTile)
		doReturn(done).`when`(combat).fightAt(progressed, monsterTile)

		assertEquals(done, service.fightTask(atStart))
	}

	@Test
	fun `an open crew chunk queued mid-task unwinds the pass at the next action`() = runTest {
		val pool = WorkPool()
		val interrupts = InterruptFlag()
		val (service, requests) = script(
			moveTargets = listOf(master, monsterTile),
			drawTasks = listOf(ScriptedTask("chicken", TaskType.MONSTERS, 3)),
			fightHp = listOf(70, 70, 70),
			monsters = mapOf("chicken" to chicken),
			interrupts = interrupts,
			onFight = { fought -> if (fought == 1) pool.queueWork("Renoir", "chicken_wing", 10) },
		)
		interrupts.requestStanding("Cloud", CrewHelpGuard.REASON) { pool.queue().any { it.state == ChunkState.OPEN } }

		assertFailsWith<PassInterrupted> { service.work(cloud(at = start)) }

		assertEquals(1, requests.count { it == "my/Cloud/action/fight" }, "the pass unwinds before the next fight")
		assertEquals(0, requests.count { it == "my/Cloud/action/task/cancel" }, "the task is kept")
		assertEquals(0, requests.count { it == "my/Cloud/action/task/complete" }, "the reward is untouched")
	}

	@Test
	fun `a completed task is collected before the guard helps`() = runTest {
		val pool = WorkPool()
		val interrupts = InterruptFlag()
		val (service, requests) = script(
			moveTargets = listOf(master, monsterTile, master, bank),
			drawTasks = listOf(ScriptedTask("chicken", TaskType.MONSTERS, 1)),
			fightHp = listOf(70),
			monsters = mapOf("chicken" to chicken),
			interrupts = interrupts,
			onFight = { pool.queueWork("Renoir", "chicken_wing", 10) },
		)
		val guard = CrewHelpGuard("Cloud", interrupts) { pool.queue().any { it.state == ChunkState.OPEN } }
		guard.activate()

		val after = service.work(cloud(at = start)) { guard.pause() }

		assertEquals(bank.mapId, after.mapId, "the pass ended at the bank")
		assertEquals(1, requests.count { it == "my/Cloud/action/task/complete" }, "the reward was collected")
		assertEquals(CrewHelpGuard.State.PAUSED, guard.state)
		guard.clear()
	}

	@Test
	fun `Cloud trades six banked coins for a random reward after a completed task`() = runTest {
		// The live reward table's gold shape (pinned from /items): a use pays
		// its effect's value into the purse.
		val bagOfGold = Item(
			name = "Small Bag of Gold",
			code = "small_bag_of_gold",
			level = 1,
			type = "consumable",
			subtype = "bag",
			description = "A small pouch containing gold coins.",
			tradeable = true,
			effects = listOf(SimpleEffect(code = "gold", value = 1000, description = "Adds 1000 gold.")),
		)
		val (service, requests) = script(
			moveTargets = listOf(master, monsterTile, master, bank, master, bank),
			drawTasks = listOf(ScriptedTask("chicken", TaskType.MONSTERS, 1)),
			fightHp = listOf(70),
			monsters = mapOf("chicken" to chicken),
			bankItems = mapOf(TaskService.TASKS_COIN to 16),
			exchangeReward = SimpleItem("small_bag_of_gold", 1),
			rewardCatalog = mapOf("small_bag_of_gold" to bagOfGold),
		)

		val after = service.work(cloud(at = start))

		assertEquals(
			listOf(
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/new",
				"monsters/chicken",
				// the gear re-check reads the banked coin's entry: a currency, no slot
				"my/bank/items",
				"items/tasks_coin",
				"my/bank/items",
				"items/tasks_coin",
				"characters/Cloud",
				"monsters/chicken",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/fight",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/complete",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/bank/deposit/gold",
				// 16 coins banked: the doctrine fires — withdraw the 6 the
				// exchange costs, back to the master, draw, use on the spot.
				"my/bank/items",
				"my/Cloud/action/bank/withdraw/item",
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/task/exchange",
				"items/small_bag_of_gold",
				"my/Cloud/action/use",
				// then the purse (task gold + the bag's 1000) is banked.
				"maps",
				"my/Cloud/action/move",
				"my/Cloud/action/bank/deposit/gold",
			),
			requests.simFetchOrderCanonical(),
			"the completed task is banked, then six of the sixteen coins buy one random reward",
		)
		assertEquals(bank.mapId, after.mapId, "the pass still ends parked at the bank")
	}

	@Test
	fun `the exchange waits for the redraw margin before spending coins`() = runTest {
		val (service, requests) = script(
			moveTargets = listOf(master, monsterTile, master, bank),
			drawTasks = listOf(ScriptedTask("chicken", TaskType.MONSTERS, 1)),
			fightHp = listOf(70),
			monsters = mapOf("chicken" to chicken),
			bankItems = mapOf(TaskService.TASKS_COIN to 15),
		)

		val after = service.work(cloud(at = start))

		assertEquals(0, requests.count { it == "my/Cloud/action/task/exchange" }, "15 coins < 16: the margin is kept")
		assertEquals(0, requests.count { it == "my/Cloud/action/bank/withdraw/item" }, "no coin leaves the bank")
		assertEquals(bank.mapId, after.mapId)
	}

	@Test
	fun `a rare exchange reward is banked, never used`() = runTest {
		// The live reward table's rare shape (pinned from /items): a task
		// material, subtype `task` — stock for the rare gear recipes.
		val magicalCure = Item(
			name = "Magical Cure",
			code = "magical_cure",
			level = 1,
			type = "resource",
			subtype = "task",
			description = "A rare task reward.",
			tradeable = true,
		)
		val (service, requests) = script(
			moveTargets = listOf(master, monsterTile, master, bank, master, bank),
			drawTasks = listOf(ScriptedTask("chicken", TaskType.MONSTERS, 1)),
			fightHp = listOf(70),
			monsters = mapOf("chicken" to chicken),
			bankItems = mapOf(TaskService.TASKS_COIN to 16),
			exchangeReward = SimpleItem("magical_cure", 1),
			rewardCatalog = mapOf("magical_cure" to magicalCure),
		)

		val after = service.work(cloud(at = start))

		assertEquals(1, requests.count { it == "my/Cloud/action/task/exchange" }, "the exchange ran")
		assertEquals(0, requests.count { it == "my/Cloud/action/use" }, "a task material is not consumable gold")
		assertTrue(
			requests.any { it == "my/Cloud/action/bank/deposit/item" },
			"the rare reward is banked for the crew",
		)
		assertEquals(bank.mapId, after.mapId)
	}

	// --- fixtures ---

	/** The live task currency (pinned from /items): a plain coin, never gear. */
	private val tasksCoin = Item(
		name = "Tasks Coin",
		code = "tasks_coin",
		level = 1,
		type = "currency",
		subtype = "",
		description = "A special coin earned by completing tasks.",
		tradeable = false,
		recyclable = false,
	)

	/** The scripted fighter: strong enough to beat the chicken in simulation. */
	private fun cloud(
		at: GameMap,
		task: ScriptedTask? = null,
		progress: Int = 0,
		hp: Int = 100,
		gold: Int = 0,
		bag: Map<String, Int> = emptyMap(),
	): Character = sampleCharacter(
		name = "Cloud",
		x = at.x,
		y = at.y,
		mapId = at.mapId,
		gold = gold,
		inventory = bag.entries
			.filter { it.value > 0 }
			.mapIndexed { index, entry -> InventorySlot(slot = index, code = entry.key, quantity = entry.value) },
	).copy(
		attackFire = 12,
		initiative = 10,
		hp = hp,
		maxHp = 100,
		task = task?.code ?: "",
		taskType = task?.type?.wireName ?: "",
		taskProgress = if (task == null) 0 else progress,
		taskTotal = task?.total ?: 0,
	)

	private fun monster(code: String, name: String, hp: Int, attackFire: Int, resFire: Int = 0) = Monster(
		name = name,
		code = code,
		level = 1,
		type = MonsterType.NORMAL,
		hp = hp,
		attackFire = attackFire,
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

	private fun tile(x: Int, y: Int, mapId: Int, name: String, skin: String) = GameMap(
		mapId = mapId,
		name = name,
		skin = skin,
		x = x,
		y = y,
		layer = MapLayer.OVERWORLD,
		access = MapAccess(type = MapAccessType.STANDARD),
	)

	private fun page(tile: GameMap) = json.encodeToString(
		DataPage.serializer(GameMap.serializer()),
		DataPage(data = listOf(tile), total = 1, page = 1, size = 100, pages = 1),
	)

	private inline fun <reified T> envelope(serializer: kotlinx.serialization.KSerializer<T>, value: T) =
		json.encodeToString(
			GameEnvelope.serializer(serializer),
			GameEnvelope(value),
		)

	private fun cooldown() = Cooldown(
		totalSeconds = 1,
		remainingSeconds = 1,
		startedAt = "2026-12-03T00:00:00Z",
		expiration = "2026-12-03T00:00:01Z",
	)

	/**
	 * The sim gate fetches the character and the monster concurrently, so the
	 * two requests can be recorded in either order: normalize the pair to
	 * (characters/…, monsters/…) before asserting the exact call chain.
	 */
	private fun List<String>.simFetchOrderCanonical(): MutableList<String> {
		val result = toMutableList()
		var index = 0
		while (index < result.size - 1) {
			val current = result[index]
			val next = result[index + 1]
			if (current.startsWith("monsters/") && next.startsWith("characters/")) {
				result[index] = next
				result[index + 1] = current
				index += 2
			} else {
				index++
			}
		}
		return result
	}

	/** A null-tolerant `any()` for stubbing Kotlin non-null parameters (the repo's matcher idiom). */
	private fun <T> anyValue(): T = any() as T
}
