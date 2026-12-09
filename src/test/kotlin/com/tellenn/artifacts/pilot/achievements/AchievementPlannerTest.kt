package com.tellenn.artifacts.pilot.achievements

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.achievement.AchievementType
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.resource.Resource
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AchievementPlannerTest {

	private val json = GameApiHttp.DEFAULT_JSON
	private val renoir = sampleCharacter(name = "Renoir")
	private val cloud = sampleCharacter(name = "Cloud")
	private val tracker = mock(AchievementTracker::class.java)

	private fun objective(
		type: AchievementType,
		target: String?,
		remaining: Int = 10,
		achievement: String = "a",
	) = AchievementObjectiveProgress(
		achievementCode = achievement,
		achievementName = achievement,
		type = type,
		target = target,
		progress = 0,
		total = remaining,
	)

	private fun resource(code: String, skill: GatheringSkill, level: Int, drop: String) =
		Resource(code = code, name = code, skill = skill, level = level, drops = listOf(DropRate(drop, 100, 1, 1)))

	private fun monster(code: String, type: MonsterType) = Monster(
		name = code,
		code = code,
		level = 1,
		type = type,
		hp = 10,
		attackFire = 0, attackEarth = 0, attackWater = 0, attackAir = 0,
		resFire = 0, resEarth = 0, resWater = 0, resAir = 0,
		criticalStrike = 0, initiative = 0,
		minGold = 0, maxGold = 0,
		drops = emptyList(),
	)

	private fun item(code: String, craft: Craft? = null) = Item(
		name = code,
		code = code,
		level = 1,
		type = "resource",
		subtype = "",
		description = "test",
		craft = craft,
		tradeable = true,
	)

	/** A game API answering the catalog reads the planner makes. */
	private fun api(
		resources: List<Resource> = emptyList(),
		monsters: List<Monster> = emptyList(),
		items: Map<String, Item> = emptyMap(),
	): GameApi {
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			when {
				path == "resources" -> respond(
					json.encodeToString(
						DataPage.serializer(Resource.serializer()),
						DataPage(resources, resources.size, 1, resources.size, 1),
					),
				)

				path == "monsters" -> respond(
					json.encodeToString(
						DataPage.serializer(Monster.serializer()),
						DataPage(monsters, monsters.size, 1, monsters.size, 1),
					),
				)

				path.startsWith("monsters/") -> {
					val code = path.removePrefix("monsters/")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Monster.serializer()),
							GameEnvelope(monsters.first { it.code == code }),
						),
					)
				}

				path.startsWith("items/") -> {
					val code = path.removePrefix("items/")
					respond(
						json.encodeToString(
							GameEnvelope.serializer(Item.serializer()),
							GameEnvelope(items.getValue(code)),
						),
					)
				}

				else -> error("unexpected path: $path")
			}
		}
		return GameApi(GameApiConfig(), GameApiHttp(GameApiConfig(), json, HttpClient(engine)))
	}

	@Test
	fun `a gathering objective resolves to the lowest resource the character can gather`() = runTest {
		val planner = AchievementPlanner(
			api(
				resources = listOf(
					resource("maple_tree", GatheringSkill.WOODCUTTING, level = 5, drop = "maple_wood"),
					resource("ash_tree", GatheringSkill.WOODCUTTING, level = 1, drop = "maple_wood"),
				),
			),
			tracker,
		)
		doReturn(listOf(objective(AchievementType.GATHERING, "maple_wood")))
			.`when`(tracker).remaining(renoir, false)

		val work = planner.plan(renoir, CharacterRole.WOODWORKER)

		assertEquals(AchievementStep.Gather("ash_tree"), work?.step, "level 5 is out of reach at level 1")
	}

	@Test
	fun `a gathering objective beyond the character's level is not planned`() = runTest {
		val planner = AchievementPlanner(
			api(resources = listOf(resource("maple_tree", GatheringSkill.WOODCUTTING, level = 5, drop = "maple_wood"))),
			tracker,
		)
		doReturn(listOf(objective(AchievementType.GATHERING, "maple_wood")))
			.`when`(tracker).remaining(renoir, false)

		assertNull(planner.plan(renoir, CharacterRole.WOODWORKER))
	}

	@Test
	fun `a boss-only drop becomes a group-up step`() = runTest {
		val planner = AchievementPlanner(
			api(monsters = listOf(monster("dragon", MonsterType.BOSS))),
			tracker,
		)
		doReturn(listOf(objective(AchievementType.COMBAT_DROP, "dragon_bone")))
			.`when`(tracker).remaining(cloud, false)

		assertEquals(AchievementStep.BossItem("dragon_bone"), planner.plan(cloud, CharacterRole.FIGHTER)?.step)
	}

	@Test
	fun `the role's own objective type is planned first`() = runTest {
		val planner = AchievementPlanner(
			api(
				monsters = listOf(monster("wolf", MonsterType.NORMAL)),
				items = mapOf("iron_bar" to item("iron_bar", Craft(skill = CraftSkill.WEAPONCRAFTING, level = 1))),
			),
			tracker,
		)
		doReturn(
			listOf(
				objective(AchievementType.CRAFTING, "iron_bar", achievement = "craft"),
				objective(AchievementType.COMBAT_KILL, "wolf", achievement = "fight"),
			),
		).`when`(tracker).remaining(cloud, false)

		assertEquals(
			AchievementStep.Fight("wolf"),
			planner.plan(cloud, CharacterRole.FIGHTER)?.step,
			"combat outranks crafting for the fighter",
		)
	}

	@Test
	fun `an objective in flight for one character is skipped by the next until released`() = runTest {
		val planner = AchievementPlanner(api(), tracker)
		val only = objective(AchievementType.TASK, null)
		doReturn(listOf(only)).`when`(tracker).remaining(renoir, false)
		doReturn(listOf(only)).`when`(tracker).remaining(cloud, false)

		val first = planner.plan(renoir, CharacterRole.CRAFTER)
		assertEquals(AchievementStep.Task, first?.step)
		assertNull(planner.plan(cloud, CharacterRole.FIGHTER), "the objective is already being worked")

		planner.release(first!!, "Renoir")
		assertTrue(planner.plan(cloud, CharacterRole.FIGHTER) != null, "released work is plannable again")
	}
}
