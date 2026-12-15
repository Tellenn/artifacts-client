package com.tellenn.artifacts.pilot

import com.tellenn.artifacts.api.model.shared.GatheringSkill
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
}
