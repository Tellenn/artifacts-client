package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.monster.Monster
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * The local fight engine — mirrors the mechanics pinned from
 * https://docs.artifactsmmo.com/concepts/stats_and_fights/ (turn order by
 * initiative, per-element attack → resistance → crit rolls, 100-turn cap).
 *
 * Upstream truth is the game itself: the already-wired `simulation/fight`
 * endpoint (`MetaApi.simulateFight`) can cross-check our winrate later.
 *
 * Engine steps, in landing order:
 *  1. basic damage — attack + damage bonuses vs resistances, initiative order,
 *     and the parallel batch runner ([runSimulation]) (landed);
 *  2. critical strikes, consumables, rewards (gold/XP/drops) — next.
 *
 * Monster effects are ignored in v1.
 */
object BattleEngine {

	/** A fight not decided by then is a loss for the character (upstream rule). */
	private const val MAX_TURNS = 100

	/** One element's hit in an attack: the element and its final damage. */
	private data class ElementStrike(val element: String, val damage: Int)

	/** Serializes [runSimulation]'s progress callbacks; they may fire from any battle worker. */
	private val progressLock = Any()

	/**
	 * Runs [iterations] battles between [character] and [monster], one parallel
	 * coroutine per battle, and aggregates the outcomes into a
	 * [SimulationReport]. With a [seed] the whole batch is reproducible (each
	 * battle gets its own derived [Random]); without it, every battle rolls
	 * independently.
	 *
	 * [onProgress] is invoked around each tenth of the batch and at completion,
	 * with `(completedBattles, totalBattles)`. It fires from the battle
	 * coroutines but is serialized, so non-thread-safe sinks are safe.
	 *
	 * Consumables are not simulated yet — the report counts them as 0. The
	 * report's sample battle is the run closest to the average turn count.
	 */
	suspend fun runSimulation(
		character: Character,
		monster: Monster,
		iterations: Int,
		seed: Long? = null,
		onProgress: ((completed: Int, total: Int) -> Unit)? = null,
	): SimulationReport {
		require(iterations > 0) { "iterations must be positive (got $iterations)" }
		val startedAt = System.nanoTime()
		val progressStep = (iterations + 9) / 10
		val completedBattles = AtomicInteger()

		val battles = coroutineScope {
			(0 until iterations).map { index ->
				async(Dispatchers.Default) {
					val random = seed?.let { Random(it * 31 + index) } ?: Random.Default
					val battle = simulateRound(character, monster, random)
					val completed = completedBattles.incrementAndGet()
					if (completed % progressStep == 0 || completed == iterations) {
						if (onProgress != null) synchronized(progressLock) { onProgress(completed, iterations) }
					}
					battle
				}
			}.awaitAll()
		}

		val wins = battles.count { it.won }
		val winnerHp = battles.filter { it.won }.map { it.hpLeft }
		val meanTurns = battles.sumOf { it.turns } / battles.size.toDouble()

		return SimulationReport(
			characterName = character.name,
			monsterName = monster.name,
			battles = iterations,
			wins = wins,
			winRate = wins * 100.0 / iterations,
			hpLeftLowest = winnerHp.minOrNull() ?: 0,
			hpLeftMean = if (winnerHp.isEmpty()) 0.0 else winnerHp.average(),
			hpLeftHighest = winnerHp.maxOrNull() ?: 0,
			consumablesTaken = 0,
			executionTime = Duration.ofNanos(System.nanoTime() - startedAt),
			sampleBattle = battles.minBy { abs(it.turns - meanTurns) },
		)
	}

	/**
	 * Simulates one battle between [character] and [monster], both starting at
	 * their full HP pool. Attackers alternate — the higher initiative strikes
	 * first (tie → higher HP pool, tie → [random]) — until one side drops or
	 * the [MAX_TURNS] cap makes it a loss for the character.
	 *
	 * The character snapshot's `attack_*` are base attacks: the engine applies
	 * the `dmg`/`dmg_*` bonuses itself, as upstream does. Monsters carry no
	 * damage-bonus stats, so their base attacks are final.
	 */
	fun simulateRound(character: Character, monster: Monster, random: Random = Random.Default): SampleBattle {
		var characterHp = character.maxHp
		var monsterHp = monster.hp
		val log = mutableListOf<String>()
		var turns = 0

		val characterFirst = characterActsFirst(character, monster, random)

		while (characterHp > 0 && monsterHp > 0 && turns < MAX_TURNS) {
			if (characterFirst) {
				monsterHp = resolveAttack(log, ++turns, character.name, characterStrikes(character, monster), monster.name, monsterHp, monster.hp)
				if (monsterHp <= 0 || turns >= MAX_TURNS) break
				characterHp = resolveAttack(log, ++turns, monster.name, monsterStrikes(monster, character), character.name, characterHp, character.maxHp)
			} else {
				characterHp = resolveAttack(log, ++turns, monster.name, monsterStrikes(monster, character), character.name, characterHp, character.maxHp)
				if (characterHp <= 0 || turns >= MAX_TURNS) break
				monsterHp = resolveAttack(log, ++turns, character.name, characterStrikes(character, monster), monster.name, monsterHp, monster.hp)
			}
		}

		val won = monsterHp <= 0 && characterHp > 0
		log += when {
			won -> "Result — ${character.name} wins in $turns turns, $characterHp HP left."
			characterHp <= 0 -> "Result — ${monster.name} wins in $turns turns; ${character.name} is left with 0 HP."
			else -> "Result — ${character.name} loses: the fight reached the $MAX_TURNS-turn cap."
		}

		return SampleBattle(won = won, turns = turns, hpLeft = max(0, characterHp), log = log)
	}

	/** Turn order: initiative, tie → higher HP pool, tie → random. */
	private fun characterActsFirst(character: Character, monster: Monster, random: Random): Boolean =
		when {
			character.initiative != monster.initiative -> character.initiative > monster.initiative
			character.maxHp != monster.hp -> character.maxHp > monster.hp
			else -> random.nextBoolean()
		}

	/**
	 * The character's attack for one turn: every element strikes independently,
	 * each with the character's global + elemental damage bonus, against the
	 * monster's matching resistance.
	 */
	private fun characterStrikes(character: Character, monster: Monster): List<ElementStrike> = listOf(
		ElementStrike("fire", elementalDamage(character.attackFire, character.dmg + character.dmgFire, monster.resFire)),
		ElementStrike("earth", elementalDamage(character.attackEarth, character.dmg + character.dmgEarth, monster.resEarth)),
		ElementStrike("water", elementalDamage(character.attackWater, character.dmg + character.dmgWater, monster.resWater)),
		ElementStrike("air", elementalDamage(character.attackAir, character.dmg + character.dmgAir, monster.resAir)),
	)

	/** The monster's attack for one turn: base attacks only (no bonus stats upstream). */
	private fun monsterStrikes(monster: Monster, character: Character): List<ElementStrike> = listOf(
		ElementStrike("fire", elementalDamage(monster.attackFire, 0, character.resFire)),
		ElementStrike("earth", elementalDamage(monster.attackEarth, 0, character.resEarth)),
		ElementStrike("water", elementalDamage(monster.attackWater, 0, character.resWater)),
		ElementStrike("air", elementalDamage(monster.attackAir, 0, character.resAir)),
	)

	/**
	 * Upstream damage formula, per element:
	 * `attack = round(base × (1 + (global + elemental bonus)/100))`,
	 * `final = round(attack × (1 − resistance/100))`, floored at 0.
	 * Rounding is half-up (`.5` rounds up), matching upstream.
	 */
	private fun elementalDamage(baseAttack: Int, totalDamageBonus: Int, resistance: Int): Int {
		if (baseAttack <= 0) return 0
		val attack = (baseAttack * (1.0 + totalDamageBonus / 100.0)).roundToInt()
		return max(0, (attack * (1.0 - resistance / 100.0)).roundToInt())
	}

	/** Applies one attack turn: logs the strike and returns the defender's HP after. */
	private fun resolveAttack(
		log: MutableList<String>,
		turn: Int,
		actor: String,
		strikes: List<ElementStrike>,
		target: String,
		targetHpBefore: Int,
		targetHpMax: Int,
	): Int {
		val hpAfter = targetHpBefore - strikes.sumOf { it.damage }
		val parts = strikes.filter { it.damage > 0 }.joinToString { "${it.element} ${it.damage}" }
		log += "Turn $turn — $actor attacks: ${parts.ifEmpty { "no damage" }} → $target at ${max(0, hpAfter)}/$targetHpMax HP"
		return hpAfter
	}
}
