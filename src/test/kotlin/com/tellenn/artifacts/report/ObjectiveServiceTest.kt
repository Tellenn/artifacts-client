package com.tellenn.artifacts.report

import com.tellenn.artifacts.engine.InterCharacterBus
import com.tellenn.artifacts.engine.ObjectiveKind
import com.tellenn.artifacts.engine.ObjectiveTracker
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
		tracker.publish("Tellenn", ObjectiveKind.JOB, "Je mine")

		val view = service().objective("Tellenn")

		assertEquals("JOB", view.kind)
		assertEquals("Je mine", view.label)
		assertEquals(Instant.parse("2026-12-14T10:00:00Z"), view.updatedAt)
	}

	@Test
	fun `a locked work chunk outranks the job label and carries its progress`() {
		bus.queueWork("Renoir", "copper", 100)
		val chunk = assertNotNull(bus.claim("Tellenn"))
		tracker.publish("Tellenn", ObjectiveKind.JOB, "Je mine")

		val view = service().objective("Tellenn")

		assertEquals("WORK", view.kind)
		assertEquals("Je récolte copper pour Renoir (0/${chunk.quantity})", view.label)
		assertEquals(chunk.createdAt, view.updatedAt)
	}

	@Test
	fun `a locked chunk shows carried progress capped at its quantity`() {
		bus.queueWork("Renoir", "iron_ore", 17)
		val chunk = assertNotNull(bus.claim("Renoir"))
		bus.carried(chunk.id, 41)

		val view = service().objective("Renoir")

		assertEquals("Je récolte iron_ore pour Renoir (17/17)", view.label)
	}

	@Test
	fun `the label counts banked and carried together`() {
		bus.queueWork("Renoir", "iron_ore", 17)
		val chunk = assertNotNull(bus.claim("Renoir"))
		bus.banked(chunk.id, 10)
		bus.carried(chunk.id, 5)

		assertEquals("Je récolte iron_ore pour Renoir (15/17)", service().objective("Renoir").label)
	}

	@Test
	fun `a manual order outranks a work chunk`() {
		bus.queueWork("Renoir", "copper", 80)
		bus.claim("Tellenn")
		tracker.publish("Tellenn", ObjectiveKind.MANUAL, "Ordre manuel : gather copper_ore ×100")

		assertEquals("MANUAL", service().objective("Tellenn").kind)
	}

	@Test
	fun `the kinds resolve in priority order and clearing falls back to the next`() {
		tracker.publish("Tellenn", ObjectiveKind.JOB, "Je mine")
		tracker.publish("Tellenn", ObjectiveKind.EVENT, "Événement Goblin Camp")
		tracker.publish("Tellenn", ObjectiveKind.RAID, "Raid Test Raid (FIGHTING)")

		assertEquals("Raid Test Raid (FIGHTING)", service().objective("Tellenn").label)

		tracker.clear("Tellenn", ObjectiveKind.RAID)
		assertEquals("Événement Goblin Camp", service().objective("Tellenn").label)

		tracker.clear("Tellenn", ObjectiveKind.EVENT)
		assertEquals("Je mine", service().objective("Tellenn").label)

		tracker.clear("Tellenn", ObjectiveKind.JOB)
		assertEquals("Au repos", service().objective("Tellenn").label)
	}

	@Test
	fun `an error replaces the idle fallback until another objective is published`() {
		tracker.publish("Tellenn", ObjectiveKind.ERROR, "Erreur : HTTP 497 (497): The character's inventory is full.")

		val failed = service().objective("Tellenn")

		assertEquals("ERROR", failed.kind)
		assertEquals("Erreur : HTTP 497 (497): The character's inventory is full.", failed.label)
		assertNotNull(failed.updatedAt)

		tracker.publish("Tellenn", ObjectiveKind.JOB, "Je mine")
		tracker.clear("Tellenn", ObjectiveKind.JOB)

		assertEquals("IDLE", service().objective("Tellenn").kind, "a new activity dropped the stale error")
		assertEquals("Au repos", service().objective("Tellenn").label)
	}

	@Test
	fun `the crew list covers every roster member in order`() {
		val objectives = service().objectives()

		assertEquals(5, objectives.size)
		assertEquals(listOf("Kepo", "Renoir", "Cloud", "Aerith", "Tellenn"), objectives.map { it.character })
	}
}
