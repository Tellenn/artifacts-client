package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.pilot.CharacterRoster
import kotlinx.coroutines.runBlocking

/**
 * Dev harness for the battle simulator — a plain `main`, no Spring boot.
 *
 * Run it with (token in the environment, same variable as the app):
 *
 * ```
 * ARTIFACTS_API_TOKEN=... ./mvnw compile exec:java \
 *   -Dexec.mainClass=com.tellenn.artifacts.simulation.BattleSimulatorMainKt \
 *   -Dexec.args="Cloud red_slime"
 * ```
 *
 * Arguments: `[characterName] [monsterCode] [battles]` — defaults to the
 * fighter pilot, a low-level monster and 100 battles.
 */
fun main(args: Array<String>) {
	val characterName = args.getOrElse(0) { "thor" }
	val monsterCode = args.getOrElse(1) { "chicken" }
	val iterations = args.getOrElse(2) { "100" }.toIntOrNull() ?: 100
	val token = System.getenv("ARTIFACTS_API_TOKEN").orEmpty()

	if (token.isBlank()) {
		println("ARTIFACTS_API_TOKEN is not set — the simulator cannot fetch game data.")
		return
	}

	runBlocking {
		GameApi(GameApiConfig(token = token)).use { api ->
			val simulator = BattleSimulator(api)

			println("Fetching battle data: $characterName vs $monsterCode ...")
			val (character, monster) = simulator.fetchBattleData(characterName, monsterCode)

			println()
			println(describeCharacter(character))
			println()
			println(describeMonster(monster))
			println()

			println("Simulating $iterations battles ...")
			val report = BattleEngine.runSimulation(character, monster, iterations) { completed, total ->
				println("Simulation progress: $completed/$total battles (${completed * 100 / total}%)")
			}
			println()
			println(renderReport(report))
		}
	}
}

/** Compact println-ready stat block for one side of the simulation. */
private fun describeCharacter(character: Character): String = buildString {
	appendLine("${character.name} — level ${character.level}, ${character.hp}/${character.maxHp} HP")
	appendLine("attacks: fire ${character.attackFire}, earth ${character.attackEarth}, water ${character.attackWater}, air ${character.attackAir}")
	appendLine("bonuses: dmg +${character.dmg}% (fire +${character.dmgFire}%, earth +${character.dmgEarth}%, water +${character.dmgWater}%, air +${character.dmgAir}%)")
	appendLine("resists: fire ${character.resFire}%, earth ${character.resEarth}%, water ${character.resWater}%, air ${character.resAir}%")
	append("crit ${character.criticalStrike}% · initiative ${character.initiative} · haste ${character.haste}%")
}

/** Compact println-ready stat block for the monster side. */
private fun describeMonster(monster: Monster): String = buildString {
	appendLine("${monster.name} (${monster.code}) — level ${monster.level} ${monster.type}, ${monster.hp} HP")
	appendLine("attacks: fire ${monster.attackFire}, earth ${monster.attackEarth}, water ${monster.attackWater}, air ${monster.attackAir}")
	appendLine("resists: fire ${monster.resFire}%, earth ${monster.resEarth}%, water ${monster.resWater}%, air ${monster.resAir}%")
	appendLine("crit ${monster.criticalStrike}% · initiative ${monster.initiative}")
	appendLine("gold: ${monster.minGold}–${monster.maxGold} · drops: ${monster.drops.size}")
	if (monster.effects.isNotEmpty()) {
		appendLine("effects: ${monster.effects.joinToString { it.code }} — ignored by the engine in v1")
	}
}
