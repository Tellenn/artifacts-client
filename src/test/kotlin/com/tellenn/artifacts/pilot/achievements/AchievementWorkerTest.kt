package com.tellenn.artifacts.pilot.achievements

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CraftProgressionService
import com.tellenn.artifacts.services.GatheringService
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.RoamingCombatService
import com.tellenn.artifacts.services.TaskManagementService
import com.tellenn.artifacts.support.sampleCharacter
import kotlinx.coroutines.test.runTest
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import kotlin.test.Test

class AchievementWorkerTest {

	private val character = sampleCharacter(name = "Kepo")
	private val gameApi = mock(GameApi::class.java)
	private val movement = mock(MovementService::class.java)
	private val bank = mock(BankService::class.java)
	private val gathering = mock(GatheringService::class.java)
	private val roaming = mock(RoamingCombatService::class.java)
	private val progression = mock(CraftProgressionService::class.java)
	private val tasks = mock(TaskManagementService::class.java)
	private val merchant = mock(MerchantService::class.java)
	private val groupUp = mock(GroupUpService::class.java)

	private fun worker() = AchievementWorker(
		gameApi, movement, bank, gathering, roaming, progression, tasks, merchant, groupUp,
	)

	@Test
	fun `gather moves to the resource and harvests once`() = runTest {
		doReturn(character).`when`(movement).moveToNearest(character, "ash_tree")
		doReturn(character).`when`(gathering).gather(character)

		worker().work(character, AchievementStep.Gather("ash_tree"))

		verify(movement).moveToNearest(character, "ash_tree")
		verify(gathering).gather(character)
	}

	@Test
	fun `grind fights one unit of the objective's item`() = runTest {
		doReturn(character).`when`(roaming).grind(character, "maple_wood", 1)

		worker().work(character, AchievementStep.Grind("maple_wood"))

		verify(roaming).grind(character, "maple_wood", 1)
	}

	@Test
	fun `a boss item asks the group-up service for that item`() = runTest {
		worker().work(character, AchievementStep.BossItem("dragon_bone"))

		verify(groupUp).requestBossFor("dragon_bone", character)
	}

	@Test
	fun `craft reuses the progression material ladder`() = runTest {
		doReturn(character).`when`(progression).craft(character, "iron_bar", 1)

		worker().work(character, AchievementStep.Craft("iron_bar"))

		verify(progression).craft(character, "iron_bar", 1)
	}

	@Test
	fun `the task step runs the fighter's task cycle`() = runTest {
		doReturn(character).`when`(tasks).work(character)

		worker().work(character, AchievementStep.Task)

		verify(tasks).work(character)
	}
}
