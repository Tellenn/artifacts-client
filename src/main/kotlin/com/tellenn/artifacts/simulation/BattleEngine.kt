package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** Potion stacks equipped per character name for a group fight. */
typealias TeamPotions = Map<String, List<EquippedPotion>>

/**
 * The local fight engine — mirrors the mechanics pinned from
 * https://docs.artifactsmmo.com/concepts/stats_and_fights/ and the `/effects`
 * catalog (turn order by initiative, per-element attack → resistance → crit
 * rolls, 100-turn cap, monster effects, equipped potions, win rewards).
 *
 * Upstream truth is the game itself: the already-wired `simulation/fight`
 * endpoint (`MetaApi.simulateFight`) can cross-check our winrate later.
 *
 * Not simulated in v1: multi-character fight mechanics (threat targeting,
 * group XP, `guard`, `healing_aura`, `vampiric_strike`, `shell` — boss/raid
 * only) and splash-restore potions. Character `effects` are equipment stat
 * effects already aggregated in the snapshot, not monster keywords.
 */
object BattleEngine {

	/** A fight not decided by then is a loss for the character (upstream rule). */
	private const val MAX_TURNS = 100

	/** One equipped potion stack: its value and how many are left in this fight. */
	private data class PotionStack(val potion: EquippedPotion, val value: Int, var remaining: Int)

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
	 * Every battle starts with the full [potions] stack. The report's sample
	 * battle is the run closest to the average turn count.
	 */
	suspend fun runSimulation(
		character: Character,
		monster: Monster,
		potions: List<EquippedPotion> = emptyList(),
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
					val battle = simulateRound(character, monster, potions, random)
					val completed = completedBattles.incrementAndGet()
					if (completed % progressStep == 0 || completed == iterations) {
						if (onProgress != null) synchronized(progressLock) { onProgress(completed, iterations) }
					}
					battle
				}
			}.awaitAll()
		}

		val wins = battles.count { it.won }
		val winners = battles.filter { it.won }
		val winnerHp = winners.map { it.hpLeft }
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
			turnsToWinMean = if (winners.isEmpty()) 0.0 else winners.sumOf { it.turns }.toDouble() / winners.size,
			consumablesTaken = battles.sumOf { it.consumablesTaken },
			executionTime = Duration.ofNanos(System.nanoTime() - startedAt),
			xpMean = if (winners.isEmpty()) 0.0 else winners.sumOf { it.xp }.toDouble() / winners.size,
			goldMean = if (winners.isEmpty()) 0.0 else winners.sumOf { it.gold }.toDouble() / winners.size,
			drops = battles.flatMap { battle -> battle.drops.map { (code, quantity) -> code to quantity } }
				.groupBy({ it.first }, { it.second })
				.mapValues { (_, quantities) -> quantities.sum() },
			sampleBattle = battles.minBy { abs(it.turns - meanTurns) },
		)
	}

	/**
	 * Simulates one battle between [character] and [monster], both starting at
	 * their full HP pool. Attackers alternate — the higher initiative strikes
	 * first (tie → higher HP pool, tie → [random]) — until one side drops or
	 * the [MAX_TURNS] cap makes it a loss for the character.
	 *
	 * Every strike rolls for a critical hit (crit stat = % chance, ×1.5 on the
	 * post-resistance damage, logged `(CRIT)`). The monster's effects tick
	 * per the `/effects` catalog. Equipped [potions]: boost potions are drunk
	 * at fight start (one per fight, effects last the fight); health potions
	 * (`restore`) are drunk at the start of the character's turn when more
	 * than half the HP is lost; antipoison potions when poisoned. Each battle
	 * starts with the full stack.
	 *
	 * The character snapshot's `attack_*` are base attacks: the engine applies
	 * the `dmg`/`dmg_*` bonuses itself, as upstream does. Monsters carry no
	 * damage-bonus stats, so their base attacks are final.
	 */
	fun simulateRound(
		character: Character,
		monster: Monster,
		potions: List<EquippedPotion> = emptyList(),
		random: Random = Random.Default,
	): SampleBattle {
		val log = mutableListOf<String>()
		var consumables = 0

		// Fight start: one boosted potion per stack is drunk; its effects last
		// the whole fight.
		val boostDamage = mutableMapOf<Element, Int>()
		val boostResistance = mutableMapOf<Element, Int>()
		var hpBoost = 0
		for (potion in potions.filter { it.quantity > 0 }) {
			val boosts = potion.effects.filter {
				it is PotionEffect.BoostDamage || it is PotionEffect.BoostResistance || it is PotionEffect.BoostHp
			}
			if (boosts.isEmpty()) continue

			consumables++
			val parts = mutableListOf<String>()
			for (effect in boosts) when (effect) {
				is PotionEffect.BoostDamage -> {
					boostDamage.merge(effect.element, effect.percent, Int::plus)
					parts += "+${effect.percent}% ${effect.element.code} damage"
				}
				is PotionEffect.BoostResistance -> {
					boostResistance.merge(effect.element, effect.percent, Int::plus)
					parts += "+${effect.percent}% ${effect.element.code} resistance"
				}
				is PotionEffect.BoostHp -> {
					hpBoost += effect.hp
					parts += "+${effect.hp} HP"
				}
				else -> {}
			}
			log += "Fight start — ${character.name} drinks a ${potion.name}: ${parts.joinToString()} for the fight."
		}

		val hero = Fighter(
			name = character.name,
			hpMax = character.maxHp + hpBoost,
			baseAttacks = Element.entries.associate { it to characterAttack(character, it) },
			damageBonus = Element.entries.associateWith { element ->
				character.dmg + characterElementDamage(character, element) + (boostDamage[element] ?: 0)
			}.toMutableMap(),
			resistance = Element.entries.associateWith { element ->
				characterElementRes(character, element) + (boostResistance[element] ?: 0)
			}.toMutableMap(),
			criticalStrike = character.criticalStrike,
			initiative = character.initiative,
		)
		val foe = Fighter(
			name = monster.name,
			hpMax = monster.hp,
			baseAttacks = Element.entries.associate { it to monsterAttack(monster, it) },
			damageBonus = Element.entries.associateWith { 0 }.toMutableMap(),
			resistance = Element.entries.associateWith { monsterRes(monster, it) }.toMutableMap(),
			criticalStrike = monster.criticalStrike,
			initiative = monster.initiative,
			effects = monster.effects.map { MonsterEffect.from(it) },
		)

		// Fight-start effects: barriers and the first protective bubble roll.
		for (fighter in listOf(hero, foe)) {
			fightStart(fighter, log, random)
		}

		val restoreStacks = potions
			.filter { potion -> potion.effects.filterIsInstance<PotionEffect.Restore>().isNotEmpty() }
			.map { potion -> PotionStack(potion, potion.effects.filterIsInstance<PotionEffect.Restore>().first().hp, potion.quantity) }
		val antipoisonStacks = potions
			.filter { potion -> potion.effects.filterIsInstance<PotionEffect.Antipoison>().isNotEmpty() }
			.map { potion -> PotionStack(potion, potion.effects.filterIsInstance<PotionEffect.Antipoison>().first().amount, potion.quantity) }

		/** Health potions: drunk at the start of the character's turn when more than half the HP is lost. */
		fun drinkRestoreIfNeeded(turn: Int) {
			if (hero.hp * 2 >= hero.hpMax) return
			for (stack in restoreStacks) {
				if (stack.remaining <= 0) continue
				stack.remaining--
				consumables++
				val healed = min(stack.value, hero.hpMax - hero.hp)
				hero.hp += healed
				log += "Turn $turn — ${hero.name} drinks a ${stack.potion.name}: +$healed HP → ${hero.hp}/${hero.hpMax} HP"
			}
		}

		/** Antipoison potions: drunk while poisoned, one per qualifying turn. */
		fun drinkAntipoisonIfNeeded(turn: Int) {
			if (hero.poison <= 0) return
			for (stack in antipoisonStacks) {
				if (stack.remaining <= 0) continue
				stack.remaining--
				consumables++
				hero.poison = max(0, hero.poison - stack.value)
				log += "Turn $turn — ${hero.name} drinks a ${stack.potion.name}: poison reduced to ${hero.poison}."
			}
		}

		val characterFirst = when {
			hero.initiative != foe.initiative -> hero.initiative > foe.initiative
			hero.hpMax != foe.hpMax -> hero.hpMax > foe.hpMax
			else -> random.nextBoolean()
		}

		var turns = 0
		while (hero.hp > 0 && foe.hp > 0 && turns < MAX_TURNS) {
			val heroActs = if (turns % 2 == 0) characterFirst else !characterFirst
			val attacker = if (heroActs) hero else foe
			val defender = if (heroActs) foe else hero
			val turn = ++turns
			if (heroActs) {
				drinkAntipoisonIfNeeded(turn)
				drinkRestoreIfNeeded(turn)
			}
			playTurn(attacker, defender, turn, log, random)
		}

		val won = foe.hp <= 0 && hero.hp > 0
		log += when {
			won -> "Result — ${hero.name} wins in $turns turns, ${hero.hp} HP left."
			hero.hp <= 0 -> "Result — ${foe.name} wins in $turns turns; ${hero.name} is left with 0 HP."
			else -> "Result — ${hero.name} loses: the fight reached the $MAX_TURNS-turn cap."
		}

		// Rewards land only on a win — a loss pays nothing.
		val xp: Int
		val gold: Int
		val drops: Map<String, Int>
		if (won) {
			xp = xpGain(character, monster)
			gold = goldLoot(monster, random)
			drops = rollDrops(character, monster, random)
			log += when {
				drops.isEmpty() -> "Loot — $xp XP, $gold gold, no drops."
				else -> "Loot — $xp XP, $gold gold, drops: ${drops.entries.joinToString { "${it.key} ×${it.value}" }}."
			}
		} else {
			xp = 0
			gold = 0
			drops = emptyMap()
		}

		return SampleBattle(
			won = won,
			turns = turns,
			hpLeft = max(0, hero.hp),
			consumablesTaken = consumables,
			xp = xp,
			gold = gold,
			drops = drops,
			log = log,
		)
	}

	/**
	 * The fight-start effects of one combatant: barriers and the first
	 * protective-bubble roll.
	 */
	private fun fightStart(fighter: Fighter, log: MutableList<String>, random: Random) {
		for (effect in fighter.effects) when (effect) {
			is MonsterEffect.Barrier -> {
				fighter.barrier += effect.hp
				log += "Fight start — ${fighter.name} raises a ${effect.hp} HP barrier."
			}
			is MonsterEffect.ProtectiveBubble -> {
				fighter.bubblePercent = effect.percentResistance
				fighter.bubbleElement = randomBubbleElement(fighter.bubbleElement, random)
				log += "Fight start — ${fighter.name}'s protective bubble guards against ${fighter.bubbleElement!!.code} (+${effect.percentResistance}% res)."
			}
			else -> {}
		}
	}

	/** One turn of the fight: the attacker's effects, ongoing damage, then the attack itself. */
	private fun playTurn(
		attacker: Fighter,
		defender: Fighter,
		turn: Int,
		log: MutableList<String>,
		random: Random,
		allies: List<Fighter> = emptyList(),
	) {
		attacker.turnsPlayed++

		// Start-of-turn bearer effects.
		for (effect in attacker.effects) when (effect) {
			is MonsterEffect.Healing -> if (attacker.turnsPlayed % 3 == 0) {
				val healed = heal(attacker, attacker.hpMax * effect.percentOfMaxHp / 100)
				if (healed > 0) {
					log += "Turn $turn — ${attacker.name}'s healing restores $healed HP → ${attacker.name} at ${attacker.hp}/${attacker.hpMax} HP"
				}
			}
			is MonsterEffect.Reconstitution -> if (attacker.turnsPlayed % effect.everyNTurns == 0) {
				attacker.hp = attacker.hpMax
				log += "Turn $turn — ${attacker.name} reconstitutes, back to ${attacker.hp}/${attacker.hpMax} HP"
			}
			is MonsterEffect.VoidDrain -> if (attacker.turnsPlayed % 4 == 0 && defender.hp > 0) {
				val drained = defender.hp * effect.percentOfEnemyHp / 100
				if (drained > 0) {
					defender.hp -= drained
					val healed = heal(attacker, drained)
					log += "Turn $turn — ${attacker.name} drains $drained HP from ${defender.name} (recovers $healed) → ${defender.name} at ${max(0, defender.hp)}/${defender.hpMax} HP"
				}
			}
			is MonsterEffect.Barrier -> if (attacker.turnsPlayed % 5 == 0) {
				attacker.barrier += effect.hp
				log += "Turn $turn — ${attacker.name}'s barrier regains ${effect.hp} HP (now ${attacker.barrier})"
			}
			is MonsterEffect.ProtectiveBubble -> {
				attacker.bubbleElement = randomBubbleElement(attacker.bubbleElement, random)
			}
			else -> {}
		}

		// Start-of-turn hero (rune) effects. Shell activates once per combat,
		// boss fights only, when the bearer is below 40% HP; it stays active
		// for this turn and the next two (upstream "for 3 turns").
		for (effect in attacker.heroEffects) when (effect) {
			is HeroEffect.Shell -> if (attacker.shellEnabled && !attacker.shellTriggered &&
				attacker.hp > 0 && attacker.hp * 100 < attacker.hpMax * 40
			) {
				attacker.shellTriggered = true
				attacker.shellUntilPlayedTurn = attacker.turnsPlayed + 2
				log += "Turn $turn — ${attacker.name}'s shell activates: +${effect.percentResistance}% resistance to all elements for 3 turns"
			}
			is HeroEffect.Guard -> {
				// The previous protection ends at the start of the bearer's turn.
				attacker.guardTarget?.guardProtector = null
				attacker.guardTarget = null
				if (attacker.guardActivations < GUARD_MAX_ACTIVATIONS) {
					val target = allies
						.filter { it !== attacker && it.hp > 0 && it.hp * 100 < it.hpMax * 50 }
						.minWithOrNull(compareBy<Fighter> { it.hp.toDouble() / it.hpMax }.thenBy { it.hp })
					if (target != null) {
						attacker.guardTarget = target
						attacker.guardPercent = effect.percentRedirected
						attacker.guardActivations++
						target.guardProtector = attacker
						log += "Turn $turn — ${attacker.name} guards ${target.name}: ${effect.percentRedirected}% of its damage is redirected (${attacker.guardActivations}/$GUARD_MAX_ACTIVATIONS activations)"
					}
				}
			}
			else -> {}
		}

		// Ongoing damage on the attacker, applied by the defender's effects.
		if (attacker.poison > 0) {
			attacker.hp -= attacker.poison
			log += "Turn $turn — ${attacker.name} suffers ${attacker.poison} poison damage → ${attacker.name} at ${max(0, attacker.hp)}/${attacker.hpMax} HP"
		}
		if (attacker.hasBurn) {
			val burnDamage = attacker.burnTick.roundToInt()
			attacker.burnTick = max(0.0, attacker.burnTick - attacker.burnStep)
			if (burnDamage > 0) {
				attacker.hp -= burnDamage
				log += "Turn $turn — ${attacker.name} suffers $burnDamage burn damage → ${attacker.name} at ${max(0, attacker.hp)}/${attacker.hpMax} HP"
			}
			if (attacker.burnTick <= 0.0) attacker.hasBurn = false
		}

		// First-turn applications to the opponent.
		if (attacker.turnsPlayed == 1) {
			for (effect in attacker.effects) when (effect) {
				is MonsterEffect.Burn -> {
					val initial = attacker.totalAttack() * effect.percentOfTotalAttack / 100
					if (initial > 0) {
						defender.hasBurn = true
						defender.burnTick = initial.toDouble()
						defender.burnStep = initial / 10.0
						log += "Turn $turn — ${attacker.name}'s burn sears into ${defender.name}: $initial damage per turn, decreasing"
					}
				}
				is MonsterEffect.Poison -> {
					defender.poison = effect.damagePerTurn
					log += "Turn $turn — ${attacker.name} poisons ${defender.name} for ${effect.damagePerTurn} damage per turn"
				}
				else -> {}
			}
		}

		if (attacker.hp <= 0 || defender.hp <= 0) return // died to ongoing damage before acting

		attack(attacker, defender, turn, log, random, allies)
		checkRageAndGreed(attacker, turn, log)
		checkRageAndGreed(defender, turn, log)
	}

	/** The attacker's strike: every element independently, with on-hit mitigation and reflection. */
	private fun attack(
		attacker: Fighter,
		defender: Fighter,
		turn: Int,
		log: MutableList<String>,
		random: Random,
		allies: List<Fighter> = emptyList(),
	) {
		val sunShield = defender.effects.filterIsInstance<MonsterEffect.SunShield>().firstOrNull()
		val guardProtector = defender.guardProtector?.takeIf { it.hp > 0 }
		var guardRedirected = 0
		var firstHit = true
		var damageTaken = 0
		var landedCrit = false
		val parts = mutableListOf<String>()

		// One crit roll per action, shared by every element: the official logs
		// show all elements critting together on a turn.
		val critRoll = attacker.criticalStrike > 0 && random.nextInt(100) < attacker.criticalStrike

		for (element in Element.entries) {
			val (strikeDamage, critical) = elementalDamage(
				attacker.baseAttacks.getValue(element),
				attacker.damageBonusFor(element),
				defender.resistanceFor(element),
				critRoll,
			)
			if (strikeDamage <= 0) continue

			var damage = strikeDamage
			var shielded = false
			var absorbed = 0
			if (critical) landedCrit = true

			// Sun shield reduces the first hit taken each turn.
			if (sunShield != null && firstHit) {
				firstHit = false
				damage = max(0, (damage * (100 - sunShield.percentReduction) / 100.0).roundToInt())
				shielded = true
			}

			// Barrier soaks damage before HP.
			if (defender.barrier > 0) {
				absorbed = min(defender.barrier, damage)
				defender.barrier -= absorbed
				damage -= absorbed
			}

			// Corrupted: each hit lowers the bearer's resistance to that element.
			for (corrupted in defender.effects.filterIsInstance<MonsterEffect.Corrupted>()) {
				defender.resistance.merge(element, -corrupted.resistanceLossPerHit, Int::plus)
			}

			// Guard: the protected ally's damage is partly redirected to the bearer.
			if (guardProtector != null && damage > 0) {
				val redirected = damage * guardProtector.guardPercent / 100
				if (redirected > 0) {
					guardProtector.hp -= redirected
					damage -= redirected
					guardRedirected += redirected
				}
			}

			if (damage > 0) defender.hp -= damage
			damageTaken += damage

			parts += buildString {
				append("${element.code} $strikeDamage")
				if (shielded) append(" (sun shield → $damage)")
				if (absorbed > 0) append(" (barrier −$absorbed)")
				if (critical) append(" (CRIT)")
			}
		}

		val barrierNote = if (defender.barrier > 0) " (barrier: ${defender.barrier})" else ""
		log += "Turn $turn — ${attacker.name} attacks: ${parts.joinToString().ifEmpty { "no damage" }} → ${defender.name} at ${max(0, defender.hp)}/${defender.hpMax} HP$barrierNote"

		if (guardProtector != null && guardRedirected > 0) {
			log += "Turn $turn — ${guardProtector.name}'s guard redirects $guardRedirected damage from ${defender.name} → ${guardProtector.name} at ${max(0, guardProtector.hp)}/${guardProtector.hpMax} HP"
		}

		// Post-crit effects of the attacker.
		if (landedCrit && attacker.hp > 0) {
			for (effect in attacker.effects) when (effect) {
				is MonsterEffect.Lifesteal -> {
					val healed = heal(attacker, attacker.totalAttack() * effect.percentOfTotalAttack / 100)
					if (healed > 0) {
						log += "Turn $turn — ${attacker.name}'s lifesteal restores $healed HP after a critical strike"
					}
				}
				is MonsterEffect.Frenzy -> {
					attacker.frenzyPercent = effect.percentDamage
					attacker.frenzyUntilTurn = attacker.turnsPlayed + 1
					log += "Turn $turn — ${attacker.name} frenzies: +${effect.percentDamage}% damage until end of next turn"
				}
				else -> {}
			}
			// Rune-granted vampiric strike: heals the lowest-HP ally from the HP
			// damage dealt this turn, at most once every 3 turns, never the bearer.
			for (effect in attacker.heroEffects) when (effect) {
				is HeroEffect.VampiricStrike -> if (turn >= attacker.vampiricNextTurn) {
					attacker.vampiricNextTurn = turn + 3
					val target = allies
						.filter { it !== attacker && it.hp > 0 }
						.minByOrNull { it.hp }
					if (target != null) {
						val healed = heal(target, damageTaken * effect.percentOfDamage / 100)
						if (healed > 0) {
							log += "Turn $turn — ${attacker.name}'s vampiric strike heals ${target.name} for $healed HP → ${target.name} at ${target.hp}/${target.hpMax} HP"
						}
					}
				}
				else -> {}
			}
		}

		// Enchanted mirror: reflects damage taken back at the attacker, at most once every 3 turns.
		for (mirror in defender.effects.filterIsInstance<MonsterEffect.EnchantedMirror>()) {
			if (damageTaken <= 0 || turn < defender.mirrorNextTurn) continue
			val reflected = damageTaken * mirror.percentReflected / 100
			if (reflected <= 0) continue
			defender.mirrorNextTurn = turn + 3
			attacker.hp -= reflected
			log += "Turn $turn — ${defender.name}'s enchanted mirror reflects $reflected damage → ${attacker.name} at ${max(0, attacker.hp)}/${attacker.hpMax} HP"
		}
	}

	/** Berserker rage and greed thresholds, checked after damage. */
	private fun checkRageAndGreed(fighter: Fighter, turn: Int, log: MutableList<String>) {
		for (effect in fighter.effects) when (effect) {
			is MonsterEffect.Greed -> {
				val stepsLost = (fighter.hpMax - fighter.hp) * 10 / fighter.hpMax
				val newSteps = stepsLost - fighter.greedSteps
				if (newSteps > 0) {
					fighter.greedSteps = stepsLost
					for (element in Element.entries) {
						fighter.damageBonus.merge(element, effect.percentDamage * newSteps, Int::plus)
					}
					log += "Turn $turn — ${fighter.name}'s greed grants +${effect.percentDamage * newSteps}% damage"
				}
			}
			is MonsterEffect.BerserkerRage -> if (!fighter.berserkerTriggered && fighter.hp * 4 < fighter.hpMax) {
				fighter.berserkerTriggered = true
				for (element in Element.entries) {
					fighter.damageBonus.merge(element, effect.percentDamage, Int::plus)
				}
				log += "Turn $turn — ${fighter.name}'s rage awakens: +${effect.percentDamage}% damage"
			}
			else -> {}
		}
	}

	/** Heals a fighter up to their pool; returns how much was actually restored. */
	private fun heal(fighter: Fighter, amount: Int): Int {
		val healed = min(amount, fighter.hpMax - fighter.hp)
		fighter.hp += healed
		return healed
	}

	/** The bubble's next element: random, never the previous one. */
	private fun randomBubbleElement(previous: Element?, random: Random): Element {
		val options = Element.entries.filter { it != previous }
		return options[random.nextInt(options.size)]
	}

	/**
	 * Upstream XP formula: `round(((monsterLevel / playerLevel) × 20 +
	 * monsterHp × 0.04) × level_penalty × monster_multiplier × wisdom_bonus)`
	 * with `wisdom_bonus = 1 + wisdom × 0.001`. In group fights [playerLevel]
	 * is the floored average team level and the wisdom is each character's own.
	 *
	 * Level penalty: same level or lower (or up to 4 above) → 1.0; 5+ levels
	 * above the monster → 0.7; 10+ above → 0. Monster multiplier: normal 1.0,
	 * elite 1.4, boss and raid_boss 2.0.
	 */
	private fun xpGain(character: Character, monster: Monster): Int =
		xpGain(character.level, character.wisdom, monster)

	private fun xpGain(playerLevel: Int, wisdom: Int, monster: Monster): Int {
		val levelPenalty = when {
			playerLevel - monster.level >= 10 -> 0.0
			playerLevel - monster.level >= 5 -> 0.7
			else -> 1.0
		}
		val typeMultiplier = when (monster.type) {
			MonsterType.NORMAL -> 1.0
			MonsterType.ELITE -> 1.4
			MonsterType.BOSS, MonsterType.RAID_BOSS -> 2.0
		}
		val wisdomBonus = 1.0 + wisdom * 0.001
		val base = (monster.level.toDouble() / playerLevel) * 20 + monster.hp * 0.04
		return (base * levelPenalty * typeMultiplier * wisdomBonus).roundToInt()
	}

	/** Gold loots uniformly in the monster's `[min_gold, max_gold]` range. */
	private fun goldLoot(monster: Monster, random: Random): Int {
		val maxGold = maxOf(monster.minGold, monster.maxGold)
		if (maxGold <= monster.minGold) return monster.minGold
		return monster.minGold + random.nextInt(maxGold - monster.minGold + 1)
	}

	/**
	 * Rolls the monster's drop table: each entry is a 1-in-`rate` chance
	 * (pinned from the OpenAPI spec: "Chance rate. (1/rate)"), scaled by the
	 * character's prospecting bonus (`1 + prospecting × 0.001`, the upstream
	 * drop-chance stat), granting a uniform quantity in
	 * `[min_quantity, max_quantity]`.
	 */
	private fun rollDrops(character: Character, monster: Monster, random: Random): Map<String, Int> {
		if (monster.drops.isEmpty()) return emptyMap()
		val prospectingBonus = 1.0 + character.prospecting * 0.001
		val drops = mutableMapOf<String, Int>()
		for (drop in monster.drops) {
			if (random.nextDouble() >= prospectingBonus / drop.rate) continue
			val quantity = if (drop.maxQuantity <= drop.minQuantity) {
				drop.minQuantity
			} else {
				drop.minQuantity + random.nextInt(drop.maxQuantity - drop.minQuantity + 1)
			}
			drops.merge(drop.code, quantity, Int::plus)
		}
		return drops
	}

	/**
	 * Upstream damage formula, per element:
	 * `attack = round(base × (1 + (global + elemental bonus)/100))`,
	 * `final = round(attack × (1 − resistance/100))`, floored at 0.
	 * A critical hit multiplies the post-resistance damage by 1.5:
	 * `crit = round(final × 1.5)`. The crit is rolled once per action and
	 * applies to every element (official `simulation/fight` logs). Rounding is
	 * half-up.
	 *
	 * @return the final damage and whether the strike crit.
	 */
	private fun elementalDamage(
		baseAttack: Int,
		totalDamageBonus: Int,
		resistance: Int,
		critical: Boolean,
	): Pair<Int, Boolean> {
		if (baseAttack <= 0) return 0 to false
		val attack = (baseAttack * (1.0 + totalDamageBonus / 100.0)).roundToInt()
		val damage = max(0, (attack * (1.0 - resistance / 100.0)).roundToInt())
		if (damage == 0 || !critical) return damage to false
		return (damage * 1.5).roundToInt() to true
	}

	/**
	 * One combatant's mutable state across a single fight: stats (attack base,
	 * damage bonus, resistance — all mutable through effects) plus the runtime
	 * state of the effects on them.
	 */
	private class Fighter(
		val name: String,
		val hpMax: Int,
		var hp: Int = hpMax,
		val baseAttacks: Map<Element, Int>,
		val damageBonus: MutableMap<Element, Int>,
		val resistance: MutableMap<Element, Int>,
		val criticalStrike: Int,
		val initiative: Int,
		/** Targeting priority in multi-character fights (upstream `threat`). */
		val threat: Int = 0,
		val effects: List<MonsterEffect> = emptyList(),
		/** Rune-granted combat keywords (characters only; monsters use [effects]). */
		val heroEffects: List<HeroEffect> = emptyList(),
		/** Shell is only active in boss/raid-boss fights (upstream rule). */
		val shellEnabled: Boolean = false,
	) {
		var turnsPlayed = 0

		/** Burn currently ticking on this fighter; decays by [burnStep] each tick. */
		var burnTick = 0.0
		var burnStep = 0.0
		var hasBurn = false

		/** Flat HP lost at the start of each of this fighter's turns. */
		var poison = 0

		/** Barrier pool: incoming damage hits this first. */
		var barrier = 0

		var berserkerTriggered = false
		var greedSteps = 0
		var frenzyPercent = 0
		var frenzyUntilTurn = 0
		var bubbleElement: Element? = null
		var bubblePercent = 0
		var mirrorNextTurn = 0

		/** Shell: once triggered, active through the bearer's [shellUntilPlayedTurn]th turn (inclusive). */
		var shellTriggered = false
		var shellUntilPlayedTurn = -1

		/** Guard: the ally this bearer currently protects, and the bearer protecting this fighter. */
		var guardTarget: Fighter? = null
		var guardProtector: Fighter? = null
		var guardPercent = 0
		var guardActivations = 0

		/** Earliest turn at which the vampiric strike may trigger again. */
		var vampiricNextTurn = 0

		/** The shell's flat all-element resistance while active. */
		val shellResistance: Int
			get() = if (shellTriggered && turnsPlayed <= shellUntilPlayedTurn) {
				heroEffects.filterIsInstance<HeroEffect.Shell>().firstOrNull()?.percentResistance ?: 0
			} else {
				0
			}

		/** Effective damage bonus for an element, frenzy included. */
		fun damageBonusFor(element: Element): Int =
			damageBonus.getValue(element) + if (turnsPlayed <= frenzyUntilTurn) frenzyPercent else 0

		/** Effective resistance for an element, protective bubble and shell included. */
		fun resistanceFor(element: Element): Int =
			resistance.getValue(element) + (if (bubbleElement == element) bubblePercent else 0) + shellResistance

		/** The bearer's total attack across all elements (drives burn and lifesteal). */
		fun totalAttack(): Int = baseAttacks.values.sum()
	}

	private fun characterAttack(character: Character, element: Element): Int = when (element) {
		Element.FIRE -> character.attackFire
		Element.EARTH -> character.attackEarth
		Element.WATER -> character.attackWater
		Element.AIR -> character.attackAir
	}

	private fun characterElementDamage(character: Character, element: Element): Int = when (element) {
		Element.FIRE -> character.dmgFire
		Element.EARTH -> character.dmgEarth
		Element.WATER -> character.dmgWater
		Element.AIR -> character.dmgAir
	}

	private fun characterElementRes(character: Character, element: Element): Int = when (element) {
		Element.FIRE -> character.resFire
		Element.EARTH -> character.resEarth
		Element.WATER -> character.resWater
		Element.AIR -> character.resAir
	}

	private fun monsterAttack(monster: Monster, element: Element): Int = when (element) {
		Element.FIRE -> monster.attackFire
		Element.EARTH -> monster.attackEarth
		Element.WATER -> monster.attackWater
		Element.AIR -> monster.attackAir
	}

	private fun monsterRes(monster: Monster, element: Element): Int = when (element) {
		Element.FIRE -> monster.resFire
		Element.EARTH -> monster.resEarth
		Element.WATER -> monster.resWater
		Element.AIR -> monster.resAir
	}

	// --- group fights (roadmap #4 group-up, simulated here; #7) ---

	/**
	 * Threat-based monster targeting in a multi-character fight (upstream):
	 * 90% the highest-threat character, 10% the lowest-HP one; ties broken by
	 * lowest HP, then randomly. Returns the chosen index.
	 *
	 * A single candidate consumes no randomness, so a one-character team
	 * keeps the exact 1v1 random stream.
	 */
	fun monsterTargetIndex(threats: List<Int>, hps: List<Int>, random: Random): Int {
		require(threats.isNotEmpty() && threats.size == hps.size) {
			"threats and hps must be non-empty and aligned (got ${threats.size}/${hps.size})"
		}
		if (threats.size == 1) return 0
		val indices = threats.indices.toList()
		return if (random.nextDouble() < TARGET_THREAT_CHANCE) {
			val best = indices.sortedWith(compareByDescending<Int> { threats[it] }.thenBy { hps[it] }).first()
			indices.filter { threats[it] == threats[best] && hps[it] == hps[best] }.random(random)
		} else {
			val lowest = hps.min()
			indices.filter { hps[it] == lowest }.random(random)
		}
	}

	/**
	 * The bearer's healing aura, at the end of each of its turns: every 2 played
	 * turns, heals every other living ally for {value}% of their max HP (never
	 * the bearer; only HP actually restored is logged).
	 */
	private fun healingAura(bearer: Fighter, team: List<Fighter>, turn: Int, log: MutableList<String>) {
		if (bearer.turnsPlayed % 2 != 0) return
		for (effect in bearer.heroEffects.filterIsInstance<HeroEffect.HealingAura>()) {
			val notes = team
				.filter { it !== bearer && it.hp > 0 }
				.mapNotNull { ally ->
					val healed = heal(ally, ally.hpMax * effect.percentOfMaxHp / 100)
					if (healed > 0) "${ally.name} +$healed HP (${ally.hp}/${ally.hpMax})" else null
				}
			if (notes.isNotEmpty()) {
				log += "Turn $turn — ${bearer.name}'s healing aura restores ${effect.percentOfMaxHp}% max HP to allies: ${notes.joinToString()}"
			}
		}
	}

	/**
	 * Decodes one character's potion loadout into group-fight terms: boost
	 * effects apply at fight start, restore/splash/antipoison become stacks
	 * drunk during the fight (same rules as 1v1).
	 */
	private fun teamPotionState(
		character: Character,
		potions: List<EquippedPotion>,
		log: MutableList<String>,
	): TeamPotionState {
		var hpBoost = 0
		val damageBoost = mutableMapOf<Element, Int>()
		val resistanceBoost = mutableMapOf<Element, Int>()
		for (potion in potions.filter { it.quantity > 0 }) {
			val boosts = potion.effects.filter {
				it is PotionEffect.BoostDamage || it is PotionEffect.BoostResistance || it is PotionEffect.BoostHp
			}
			if (boosts.isEmpty()) continue
			val parts = mutableListOf<String>()
			for (effect in boosts) when (effect) {
				is PotionEffect.BoostDamage -> {
					damageBoost.merge(effect.element, effect.percent, Int::plus)
					parts += "+${effect.percent}% ${effect.element.code} damage"
				}
				is PotionEffect.BoostResistance -> {
					resistanceBoost.merge(effect.element, effect.percent, Int::plus)
					parts += "+${effect.percent}% ${effect.element.code} resistance"
				}
				is PotionEffect.BoostHp -> {
					hpBoost += effect.hp
					parts += "+${effect.hp} HP"
				}
				else -> {}
			}
			log += "Fight start — ${character.name} drinks a ${potion.name}: ${parts.joinToString()} for the fight."
		}
		return TeamPotionState(
			hpBoost = hpBoost,
			damageBoost = damageBoost,
			resistanceBoost = resistanceBoost,
			restore = potions
				.filter { p -> p.quantity > 0 && p.effects.any { it is PotionEffect.Restore } }
				.map { p -> PotionStack(p, p.effects.filterIsInstance<PotionEffect.Restore>().first().hp, p.quantity) },
			splash = potions
				.filter { p -> p.quantity > 0 && p.effects.any { it is PotionEffect.SplashRestore } }
				.map { p -> PotionStack(p, p.effects.filterIsInstance<PotionEffect.SplashRestore>().first().hp, p.quantity) },
			antipoison = potions
				.filter { p -> p.quantity > 0 && p.effects.any { it is PotionEffect.Antipoison } }
				.map { p -> PotionStack(p, p.effects.filterIsInstance<PotionEffect.Antipoison>().first().amount, p.quantity) },
		)
	}

	/**
	 * Drinks at the start of a hero's turn: antipoison while poisoned, splash
	 * restore on the most-wounded ally below 50% HP (catalog: "Restores {value}
	 * HP at the start of the turn to another character who has lost the most
	 * health if that character has less than 50% of their health points
	 * remaining"), then restore when the drinker itself is below half HP
	 * (the 1v1 rule).
	 */
	private fun drinkTeamPotions(
		hero: Fighter,
		state: TeamPotionState,
		team: List<Fighter>,
		turn: Int,
		log: MutableList<String>,
	) {
		if (hero.poison > 0) {
			for (stack in state.antipoison) {
				if (stack.remaining <= 0) continue
				stack.remaining--
				hero.poison = max(0, hero.poison - stack.value)
				log += "Turn $turn — ${hero.name} drinks a ${stack.potion.name}: poison reduced to ${hero.poison}."
			}
		}
		for (stack in state.splash) {
			if (stack.remaining <= 0) continue
			val target = team
				.filter { it !== hero && it.hp > 0 && it.hp * 2 < it.hpMax }
				.maxByOrNull { it.hpMax - it.hp }
				?: continue
			stack.remaining--
			val healed = heal(target, stack.value)
			log += "Turn $turn — ${hero.name} drinks a ${stack.potion.name}: ${target.name} +$healed HP (${target.hp}/${target.hpMax})"
		}
		if (hero.hp * 2 >= hero.hpMax) return
		for (stack in state.restore) {
			if (stack.remaining <= 0) continue
			stack.remaining--
			val healed = min(stack.value, hero.hpMax - hero.hp)
			hero.hp += healed
			log += "Turn $turn — ${hero.name} drinks a ${stack.potion.name}: +$healed HP → ${hero.hp}/${hero.hpMax} HP"
		}
	}

	/**
	 * Simulates one group fight: up to 3 characters against one boss, in
	 * initiative order across every combatant, the monster targeting by
	 * [monsterTargetIndex]. Potions follow the 1v1 system per character
	 * ([potions] by character name): boosts at fight start, restore and
	 * antipoison at the start of a turn, splash restore heals the other allies.
	 * Rewards: group XP (floored average team level, each character's own
	 * wisdom bonus); boss gold/drops are per character upstream and are not
	 * modelled here (the gate reads the win rate).
	 */
	fun simulateTeamRound(
		team: List<Character>,
		monster: Monster,
		random: Random = Random.Default,
		potions: TeamPotions = emptyMap(),
	): TeamSampleBattle {
		require(team.isNotEmpty()) { "a group fight needs at least one character" }
		val log = mutableListOf<String>()

		val potionStates = team.associate { character ->
			character.name to teamPotionState(character, potions[character.name].orEmpty(), log)
		}

		val heroes = team.map { character ->
			val potionState = potionStates.getValue(character.name)
			Fighter(
				name = character.name,
				hpMax = character.maxHp + potionState.hpBoost,
				baseAttacks = Element.entries.associate { it to characterAttack(character, it) },
				damageBonus = Element.entries.associateWith { element ->
					character.dmg + characterElementDamage(character, element) +
						(potionState.damageBoost[element] ?: 0)
				}.toMutableMap(),
				resistance = Element.entries.associateWith { element ->
					characterElementRes(character, element) + (potionState.resistanceBoost[element] ?: 0)
				}.toMutableMap(),
				criticalStrike = character.criticalStrike,
				initiative = character.initiative,
				threat = character.threat,
				heroEffects = character.effects.mapNotNull { HeroEffect.from(it) },
				shellEnabled = monster.type == MonsterType.BOSS || monster.type == MonsterType.RAID_BOSS,
			)
		}
		val foe = Fighter(
			name = monster.name,
			hpMax = monster.hp,
			baseAttacks = Element.entries.associate { it to monsterAttack(monster, it) },
			damageBonus = Element.entries.associateWith { 0 }.toMutableMap(),
			resistance = Element.entries.associateWith { monsterRes(monster, it) }.toMutableMap(),
			criticalStrike = monster.criticalStrike,
			initiative = monster.initiative,
			effects = monster.effects.map { MonsterEffect.from(it) },
		)

		heroes.forEach { fightStart(it, log, random) }
		fightStart(foe, log, random)
		log += "Group fight start — ${heroes.joinToString { it.name }} vs ${foe.name}."

		// Initiative order across every combatant; ties: higher HP pool first.
		val order = (heroes + foe).sortedWith(
			compareByDescending<Fighter> { it.initiative }.thenByDescending { it.hpMax },
		)

		var turns = 0
		while (foe.hp > 0 && heroes.any { it.hp > 0 } && turns < MAX_TURNS) {
			for (actor in order) {
				if (actor.hp <= 0 || foe.hp <= 0) continue
				val turn = ++turns
				if (actor === foe) {
					val alive = heroes.filter { it.hp > 0 }
					if (alive.isEmpty()) continue
					val target = alive[monsterTargetIndex(alive.map { it.threat }, alive.map { it.hp }, random)]
					playTurn(foe, target, turn, log, random)
				} else {
					drinkTeamPotions(actor, potionStates.getValue(actor.name), heroes, turn, log)
					playTurn(actor, foe, turn, log, random, heroes)
					if (actor.hp > 0) healingAura(actor, heroes, turn, log)
				}
			}
		}

		val won = foe.hp <= 0 && heroes.any { it.hp > 0 }
		log += when {
			won -> "Result — the team wins in $turns turns."
			heroes.none { it.hp > 0 } -> "Result — ${foe.name} wins in $turns turns; the whole team is down."
			else -> "Result — the team loses: the fight reached the $MAX_TURNS-turn cap."
		}

		val groupLevel = team.sumOf { it.level } / team.size
		return TeamSampleBattle(
			won = won,
			turns = turns,
			survivorsHp = heroes.associate { it.name to max(0, it.hp) },
			xpPerCharacter = team.associate { it.name to if (won) xpGain(groupLevel, it.wisdom, monster) else 0 },
			log = log,
		)
	}

	/**
	 * Runs [iterations] group fights in parallel and aggregates them, like
	 * [runSimulation] does for 1v1: the fighter's boss gate reads
	 * [TeamSimulationReport.winRate].
	 */
	suspend fun runTeamSimulation(
		team: List<Character>,
		monster: Monster,
		iterations: Int,
		seed: Long? = null,
		potions: TeamPotions = emptyMap(),
	): TeamSimulationReport {
		require(iterations > 0) { "iterations must be positive (got $iterations)" }
		val battles = coroutineScope {
			(0 until iterations).map { index ->
				async(Dispatchers.Default) {
					val random = seed?.let { Random(it * 31 + index) } ?: Random.Default
					simulateTeamRound(team, monster, random, potions)
				}
			}.awaitAll()
		}
		val wins = battles.count { it.won }
		val winners = battles.filter { it.won }
		val survivals = battles.count { battle -> battle.survivorsHp.values.all { it > 0 } }
		val meanTurns = battles.sumOf { it.turns } / battles.size.toDouble()
		return TeamSimulationReport(
			teamNames = team.map { it.name },
			monsterName = monster.name,
			battles = iterations,
			wins = wins,
			winRate = wins * 100.0 / iterations,
			survivals = survivals,
			survivalRate = survivals * 100.0 / iterations,
			turnsToWinMean = if (winners.isEmpty()) 0.0 else winners.sumOf { it.turns }.toDouble() / winners.size,
			sampleBattle = battles.minBy { abs(it.turns - meanTurns) },
		)
	}

	/** Multi-character targeting: the highest-threat character is picked 90% of the time. */
	private const val TARGET_THREAT_CHANCE = 0.9

	/** Guard activates at most this many times per combat (upstream rule). */
	private const val GUARD_MAX_ACTIVATIONS = 3

	/** A group fighter's potion stacks for one battle (reset every battle, like 1v1). */
	private class TeamPotionState(
		val hpBoost: Int,
		val damageBoost: Map<Element, Int>,
		val resistanceBoost: Map<Element, Int>,
		val restore: List<PotionStack>,
		val splash: List<PotionStack>,
		val antipoison: List<PotionStack>,
	)
}
