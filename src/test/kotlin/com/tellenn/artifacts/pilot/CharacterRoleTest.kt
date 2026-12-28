package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.model.shared.GatheringSkill
import com.tellenn.artifacts.services.GroupFightRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CharacterRoleTest {

	@Test
	fun `each gatherer prefers its own trade`() {
		assertEquals(0, CharacterRole.MINER.affinity(GatheringSkill.MINING))
		assertEquals(1, CharacterRole.MINER.affinity(GatheringSkill.WOODCUTTING))

		assertEquals(0, CharacterRole.WOODWORKER.affinity(GatheringSkill.WOODCUTTING))
		assertEquals(1, CharacterRole.WOODWORKER.affinity(GatheringSkill.MINING))

		assertEquals(0, CharacterRole.ALCHEMIST_COOK.affinity(GatheringSkill.ALCHEMY))
		assertEquals(1, CharacterRole.ALCHEMIST_COOK.affinity(GatheringSkill.FISHING))
	}

	@Test
	fun `combat is the fighter's and the crafter's specialty`() {
		assertEquals(0, CharacterRole.FIGHTER.affinity(null))
		assertEquals(0, CharacterRole.CRAFTER.affinity(null))

		assertTrue(
			CharacterRole.FIGHTER.affinity(GatheringSkill.MINING) > 0,
			"a gathering chunk is a fallback for a combat role, never its specialty",
		)
	}

	@Test
	fun `in a group fight the fighter tanks and everyone else strikes`() {
		assertEquals(GroupFightRole.TANK, CharacterRole.FIGHTER.groupFightRole())
		assertEquals(GroupFightRole.STRIKER, CharacterRole.CRAFTER.groupFightRole())
		assertEquals(GroupFightRole.STRIKER, CharacterRole.WOODWORKER.groupFightRole())
		assertEquals(GroupFightRole.STRIKER, CharacterRole.ALCHEMIST_COOK.groupFightRole())
		assertEquals(GroupFightRole.STRIKER, CharacterRole.MINER.groupFightRole())
	}

	@Test
	fun `a named crew member's group-fight job follows the roster`() {
		assertEquals(GroupFightRole.TANK, groupFightRoleOf("Cloud"))
		assertEquals(GroupFightRole.STRIKER, groupFightRoleOf("Renoir"))
		assertEquals(GroupFightRole.STRIKER, groupFightRoleOf("Kepo"))
		assertEquals(GroupFightRole.STRIKER, groupFightRoleOf("Stranger"), "outside the roster, attack is the default")
	}
}
