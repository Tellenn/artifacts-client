package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.InterruptFlag
import com.tellenn.artifacts.api.InterruptReason
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.crew.CharacterRole
import com.tellenn.artifacts.crew.CharacterRoster
import com.tellenn.artifacts.crew.groupFightRoleOf
import com.tellenn.artifacts.engine.GroupUpBoard
import com.tellenn.artifacts.engine.GroupUpCall
import com.tellenn.artifacts.engine.GroupUpState
import com.tellenn.artifacts.engine.GroupUpTarget
import com.tellenn.artifacts.engine.PassKind
import com.tellenn.artifacts.engine.PassLane
import com.tellenn.artifacts.engine.PassObjective
import com.tellenn.artifacts.engine.WorkPool
import com.tellenn.artifacts.observability.ArtifactsClientMetrics
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.TaskGearService
import com.tellenn.artifacts.simulation.BattleEngine
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import kotlin.math.abs

/**
 * The group-up pass (roadmap #4): a boss rendezvous for the fighter plus two
 * helpers, stepped one stage per pass so a pass stays short and keeps the
 * normal cooldown pacing.
 *
 * While a call is live for the character, the engine runs this instead of the
 * job's pass ([com.tellenn.artifacts.engine.JobEngine]):
 *
 *  - **REQUESTED** — release the work-chunk lock the interrupted pass held
 *    (the queue must not keep a ghost lock), travel to the boss tile, equip
 *    group-fight gear for the boss by role (the fighter tanks, the two
 *    helpers strike — `TaskGearService.equipGroupFightGear`), mark ready;
 *  - **READY** — the leader (the fighter) verifies the whole team stands on
 *    the boss map, starts the fight with `participants`, then clears the call.
 *
 * The interrupt is action-granular ([InterruptFlag] + the timegate): the
 * running action always completes, the next one never starts.
 */
@Service
class GroupUpService(
	private val gameApi: GameApi,
	private val movement: MovementService,
	private val gear: TaskGearService,
	private val pool: WorkPool,
	private val groupUps: GroupUpBoard,
	private val interrupts: InterruptFlag,
	private val metrics: ArtifactsClientMetrics = ArtifactsClientMetrics.NONE,
) : PassLane {

	private val log = LoggerFactory.getLogger(GroupUpService::class.java)

	override val kind: PassKind = PassKind.GROUP_UP

	/** Published by the engine while a group-up step runs; the group-up lane reports nothing itself. */
	override val label: String? = "Je rassemble l'équipe"

	/** One group-up step for [name]; false when no live call concerns it (the job pass runs then). */
	override suspend fun step(name: String, objective: PassObjective): Boolean {
		val call = groupUps.groupUpCall() ?: return false
		if (name !in call.participants) return false
		interrupts.clear(name) // this pass is the interrupt's destination
		when (call.state) {
			GroupUpState.REQUESTED -> {
				val character = gameApi.docs.characters.get(name)
				pool.lockedBy(name)?.let { pool.release(it.id) }
				if (prepare(character, call)) groupUps.markGroupUpReady(name)
			}

			GroupUpState.READY -> if (name == call.leader) {
				leadFight(gameApi.docs.characters.get(name), call)
			}

			GroupUpState.FIGHTING, GroupUpState.FAILED -> {}
		}
		return true
	}

	/** Travel to the boss tile and equip for it; true only once actually there. */
	private suspend fun prepare(character: Character, call: GroupUpCall): Boolean {
		val tile = movement.tile(call.target.mapId)
		val there = movement.travelTo(character, tile)
		if (there.mapId != tile.mapId || there.x != tile.x || there.y != tile.y) {
			log.info(
				"{} has not reached the group-up tile yet (map {} ({},{})).",
				character.name, call.target.mapId, call.target.x, call.target.y,
			)
			return false
		}
		// Equipping can trip to the bank (withdraw, equip, deposit) and ends
		// there: come back to the call tile before ready — a participant
		// marked ready at the bank stalls the leader until the call expires
		// (bugs.md, 2026-12-08). [moveTo] also covers the same-map bank,
		// where [travelTo] would stay put. The group-fight doctrine dresses
		// the crew by role: the leader (the fighter) tanks, the others strike.
		val geared = gear.equipGroupFightGear(there, call.bossCode, groupFightRoleOf(there.name))
		val back = movement.moveTo(geared, tile)
		if (back.mapId != tile.mapId || back.x != tile.x || back.y != tile.y) {
			log.info(
				"{} geared for \"{}\" but is not back on the tile yet (map {} ({},{})).",
				character.name, call.bossCode, back.mapId, back.x, back.y,
			)
			return false
		}
		log.info("{} is ready for the group-up on \"{}\".", character.name, call.bossCode)
		return true
	}

	/** The leader's step: all three on the boss map, then one fight with the team. */
	private suspend fun leadFight(character: Character, call: GroupUpCall) {
		val live = gameApi.docs.account.myCharacters().associateBy { it.name }
		val team = call.participants.map { live[it] ?: gameApi.docs.characters.get(it) }
		val missing = team.filter { it.mapId != call.target.mapId }
		if (missing.isNotEmpty()) {
			log.info(
				"{}: waiting for {} before fighting \"{}\".",
				character.name, missing.map { it.name }, call.bossCode,
			)
			return
		}

		groupUps.startGroupUpFight()
		val participants = call.participants - character.name
		val result = gameApi.actions.characters.fight(character.name, participants)
		metrics.combatFight(result.fight.result.name.lowercase(), "group")
		groupUps.finishGroupUp()
		val after = result.characters.firstOrNull { it.name == character.name }
		log.info(
			"{} fought \"{}\" with {}: {} in {} turns → {} HP. Loot banks on the next pass.",
			character.name, call.bossCode, participants, result.fight.result, result.fight.turns, after?.hp,
		)
	}

	/**
	 * The boss trigger: [itemCode] may drop from a boss — either a gear need
	 * the crafter cannot craft at all ([CrafterJob]'s `bossOnlyNeeds`), or a
	 * queued chunk whose item only boss-type monsters drop (the combat lane
	 * [com.tellenn.artifacts.pilot.jobs.CombatChunkWork], which cannot grind
	 * it solo). Among the bosses that drop it, nearest first, the first whose
	 * team fight passes the gate (≥[MIN_WIN_RATE]% over [SIM_BATTLES] battles)
	 * gets a group-up call, and every participant is flagged for the
	 * interrupt. Returns true when a call was posted.
	 */
	suspend fun requestBossFor(itemCode: String, requester: Character): Boolean {
		if (groupUps.groupUpCall() != null) return false
		val bosses = gameApi.docs.monsters.getAll(drop = itemCode, size = 100).data
			.filter { it.type == MonsterType.BOSS }
		if (bosses.isEmpty()) return false

		val candidates = bosses.mapNotNull { boss ->
			val tile = tileOf(requester, boss.code) ?: return@mapNotNull null
			boss to tile
		}.sortedBy { (_, tile) -> distance(requester, tile) }

		for ((boss, tile) in candidates) {
			if (postCall(boss, tile, requester)) return true
		}
		return false
	}

	/**
	 * A manual boss order (roadmap #12): post a group-up call for [bossCode]
	 * when the team gate passes. Returns true when the call was posted; false
	 * when a call is already live, no tile hosts the boss, or the team is not
	 * safe enough. The order's report says so; the logs say which.
	 */
	suspend fun requestBoss(bossCode: String, requester: Character): Boolean {
		if (groupUps.groupUpCall() != null) return false
		val boss = gameApi.docs.monsters.get(bossCode)
		check(boss.type == MonsterType.BOSS) { "\"$bossCode\" is not a boss (type ${boss.type.name.lowercase()})." }
		val tile = tileOf(requester, boss.code) ?: return false
		return postCall(boss, tile, requester)
	}

	/** Post the call when the 3-member team simulation passes the gate; flags every participant. */
	private suspend fun postCall(boss: Monster, tile: GameMap, requester: Character): Boolean {
		val team = participants()
		val leader = CharacterRoster.byRole(CharacterRole.FIGHTER) ?: return false
		val report = BattleEngine.runTeamSimulation(team, boss, iterations = SIM_BATTLES)
		log.info(
			"Boss gate: {} vs \"{}\": {}% wins over {} battles (needs >= {}%).",
			team.map { it.name }, boss.code, report.winRate, SIM_BATTLES, MIN_WIN_RATE,
		)
		if (report.winRate < MIN_WIN_RATE) return false
		groupUps.requestGroupUp(
			bossCode = boss.code,
			target = GroupUpTarget(tile.mapId, tile.x, tile.y),
			leader = leader.name,
			participants = team.map { it.name },
			requester = requester.name,
		)
		team.forEach { interrupts.request(it.name, InterruptReason.GROUP_UP) }
		return true
	}

	/** The nearest tile hosting [code], null when the world has none. */
	private suspend fun tileOf(character: Character, code: String): GameMap? =
		runCatching { movement.nearestTile(character, contentCode = code) }.getOrNull()

	/** v1 helpers are always the fighter, the crafter and the woodworker. */
	private suspend fun participants(): List<Character> = listOf(
		CharacterRole.FIGHTER,
		CharacterRole.CRAFTER,
		CharacterRole.WOODWORKER,
	).map { role ->
		val member = CharacterRoster.byRole(role) ?: error("the roster has no $role")
		gameApi.docs.characters.get(member.name)
	}

	/** Rough travel weight: same map first, then Manhattan distance. */
	private fun distance(character: Character, tile: GameMap): Int =
		(if (character.mapId == tile.mapId) 0 else 1000) +
			abs(character.x - tile.x) + abs(character.y - tile.y)

	companion object {
		/** Battles the boss gate runs; the local engine is cheap and needs no API calls. */
		private const val SIM_BATTLES = 30

		/** Minimum simulated team win rate (percent) before a boss is attempted. */
		private const val MIN_WIN_RATE = 90.0
	}
}
