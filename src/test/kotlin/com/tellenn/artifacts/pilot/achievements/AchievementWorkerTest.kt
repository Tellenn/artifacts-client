package com.tellenn.artifacts.pilot.achievements

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.actions.CharacterActionsApi
import com.tellenn.artifacts.api.documentation.ItemsApi
import com.tellenn.artifacts.api.model.action.RecyclingActionData
import com.tellenn.artifacts.api.model.action.RecyclingItems
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.MapContentType
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.pilot.GroupUpService
import com.tellenn.artifacts.services.BankService
import com.tellenn.artifacts.services.CraftPlanner
import com.tellenn.artifacts.services.GatheringService
import com.tellenn.artifacts.services.MaterialCrafter
import com.tellenn.artifacts.services.MerchantService
import com.tellenn.artifacts.services.MovementService
import com.tellenn.artifacts.services.RoamingCombatService
import com.tellenn.artifacts.services.TaskManagementService
import com.tellenn.artifacts.support.sampleCharacter
import kotlinx.coroutines.test.runTest
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import kotlin.test.Test

class AchievementWorkerTest {

	private val character = sampleCharacter(name = "Kepo")
	private val gameApi = mock(GameApi::class.java)
	private val movement = mock(MovementService::class.java)
	private val bank = mock(BankService::class.java)
	private val gathering = mock(GatheringService::class.java)
	private val roaming = mock(RoamingCombatService::class.java)
	/** The acquisition ladder seam — the worker never sees the crafter's whole pass. */
	private val crafter = mock(MaterialCrafter::class.java)
	private val planner = mock(CraftPlanner::class.java)
	private val tasks = mock(TaskManagementService::class.java)
	private val merchant = mock(MerchantService::class.java)
	private val groupUp = mock(GroupUpService::class.java)

	private fun worker() = AchievementWorker(
		gameApi, movement, bank, gathering, roaming, crafter, planner, tasks, merchant, groupUp,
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
		doReturn(character).`when`(crafter).craft(character, "iron_bar", 1)

		worker().work(character, AchievementStep.Craft("iron_bar"))

		verify(crafter).craft(character, "iron_bar", 1)
	}

	@Test
	fun `the task step runs the fighter's task cycle`() = runTest {
		doReturn(character).`when`(tasks).work(character)

		worker().work(character, AchievementStep.Task)

		verify(tasks).work(character)
	}

	@Test
	fun `recycling picks a plain leftover, never a piece that cost a task material`() = runTest {
		// The owner's doctrine (2026-12): an item that cost a rare element is
		// equipment for the crew, not endgame recycle fodder.
		fun ring(code: String, material: String, level: Int) = Item(
			name = code,
			code = code,
			level = level,
			type = "ring",
			subtype = "",
			description = "A scripted ring.",
			tradeable = true,
			recyclable = true,
			craft = Craft(skill = CraftSkill.JEWELRYCRAFTING, level = 1, items = listOf(SimpleItem(material, 1))),
		)
		val plainRing = ring("plain_ring", "copper", level = 5)
		val rareRing = ring("rare_ring", "magical_cure", level = 1)

		val itemsApi = mock(ItemsApi::class.java)
		val documentation = mock(GameApi.Documentation::class.java)
		val charactersApi = mock(CharacterActionsApi::class.java)
		val actions = mock(GameApi.Actions::class.java)
		doReturn(documentation).`when`(gameApi).docs
		doReturn(itemsApi).`when`(documentation).items
		doReturn(actions).`when`(gameApi).actions
		doReturn(charactersApi).`when`(actions).characters
		doReturn(plainRing).`when`(itemsApi).get("plain_ring")
		doReturn(rareRing).`when`(itemsApi).get("rare_ring")
		doReturn(true).`when`(planner).requiresRareMaterial(rareRing)
		doReturn(false).`when`(planner).requiresRareMaterial(plainRing)
		doReturn(
			RecyclingActionData(
				cooldown = Cooldown(1, 1, "2026-12-03T00:00:00Z", "2026-12-03T00:00:01Z"),
				details = RecyclingItems(items = emptyList()),
				character = character,
			),
		).`when`(charactersApi).recycling(character.name, "plain_ring", 1)

		doReturn(mapOf("plain_ring" to 1, "rare_ring" to 1)).`when`(bank).contents()
		doReturn(character).`when`(movement).moveToNearest(character, MapContentType.BANK)
		doReturn(character).`when`(bank).withdraw(character, listOf(SimpleItem("plain_ring", 1)))
		doReturn(character).`when`(bank).depositAll(character)

		worker().work(character, AchievementStep.Recycle)

		// The rare ring is the LOWER level: without the guard it would be the pick.
		verify(charactersApi).recycling(character.name, "plain_ring", 1)
		verify(charactersApi, never()).recycling(character.name, "rare_ring", 1)
	}
}
