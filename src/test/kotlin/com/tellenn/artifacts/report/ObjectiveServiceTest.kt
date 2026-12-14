package com.tellenn.artifacts.report

import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.pilot.ObjectiveKind
import com.tellenn.artifacts.pilot.ObjectiveTracker
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ObjectiveServiceTest {

	private val tracker = ObjectiveTracker()
	private val bus = InterCharacterBus()

	private fun service() = ObjectiveService(tracker, bus)

	@Test
	fun `a character with nothing running is idle`() {
		val view = service().objective("Tellenn")

		assertEquals("Tellenn", view.character)
		assertEquals("IDLE", view.kind)
		assertEquals("Au repos", view.label)
		assertNull(view.updatedAt)
	}

	@Test
	fun `a published job label resolves with its timestamp`() {
		tracker.clock = Clock.fixed(Instant.parse("2026-12-14T10:00:00Z"), ZoneOffset.UTC)
		tracker.publish("Tellenn", ObjectiveKind.JOB, "Mineur : extraction")

		val view = service().objective("Tellenn")

		assertEquals("JOB", view.kind)
		assertEquals("Mineur : extraction", view.label)
		assertEquals(Instant.parse("2026-12-14T10:00:00Z"), view.updatedAt)
	}

	@Test
	fun `a locked work chunk outranks the job label and carries its progress`() {
		bus.queueWork("Tellenn", "Renoir", "copper", 100)
		val chunk = assertNotNull(bus.claim("Tellenn"))
		tracker.publish("Tellenn", ObjectiveKind.JOB, "Mineur : extraction")

		val view = service().objective("Tellenn")

		assertEquals("WORK", view.kind)
		assertEquals("Récolte copper pour Renoir (0/${chunk.quantity})", view.label)
		assertEquals(chunk.createdAt, view.updatedAt)
	}

	@Test
	fun `a manual order outranks a work chunk`() {
		bus.queueWork("Tellenn", "Renoir", "copper", 80)
		bus.claim("Tellenn")
		tracker.publish("Tellenn", ObjectiveKind.MANUAL, "Ordre manuel : gather copper_ore ×100")

		assertEquals("MANUAL", service().objective("Tellenn").kind)
	}

	@Test
	fun `the kinds resolve in priority order and clearing falls back to the next`() {
		tracker.publish("Tellenn", ObjectiveKind.JOB, "Mineur : extraction")
		tracker.publish("Tellenn", ObjectiveKind.EVENT, "Événement Goblin Camp")
		tracker.publish("Tellenn", ObjectiveKind.RAID, "Raid Test Raid (FIGHTING)")

		assertEquals("Raid Test Raid (FIGHTING)", service().objective("Tellenn").label)

		tracker.clear("Tellenn", ObjectiveKind.RAID)
		assertEquals("Événement Goblin Camp", service().objective("Tellenn").label)

		tracker.clear("Tellenn", ObjectiveKind.EVENT)
		assertEquals("Mineur : extraction", service().objective("Tellenn").label)

		tracker.clear("Tellenn", ObjectiveKind.JOB)
		assertEquals("Au repos", service().objective("Tellenn").label)
	}

	@Test
	fun `the crew list covers every roster member in order`() {
		val objectives = service().objectives()

		assertEquals(5, objectives.size)
		assertEquals(listOf("Kepo", "Renoir", "Cloud", "Aerith", "Tellenn"), objectives.map { it.character })
	}
}
