package com.tellenn.artifacts.pilot.jobs

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.pilot.CharacterRole
import com.tellenn.artifacts.services.TaskManagementService
import org.springframework.stereotype.Service

/**
 * The job of the [CharacterRole.FIGHTER] (Cloud, skin `vip_founder`).
 *
 * Task fighter: keep a task, check the local battle simulator before ever
 * fighting, grind the task's monster, rest under 55% HP, complete and bank —
 * all inside [TaskManagementService]. Later: first in line for group-up boss
 * fights and raids.
 */
@Service
class FighterJob(
	private val gameApi: GameApi,
	private val taskManagement: TaskManagementService,
) : CharacterJob {

	override val role: CharacterRole = CharacterRole.FIGHTER

	override suspend fun pass(name: String) {
		taskManagement.work(gameApi.docs.characters.get(name))
	}
}
