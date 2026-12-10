package com.tellenn.artifacts.services

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.GameApiHttp
import com.tellenn.artifacts.api.GameEnvelope
import com.tellenn.artifacts.api.model.action.SkillActionData
import com.tellenn.artifacts.api.model.item.Craft
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CraftSkill
import com.tellenn.artifacts.api.model.shared.Drop
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.shared.SkillDetails
import com.tellenn.artifacts.support.sampleCharacter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CraftServiceTest {

	private val json = GameApiHttp.DEFAULT_JSON

	private val dagger = Item(
		name = "Copper Dagger",
		code = "copper_dagger",
		level = 1,
		type = "weapon",
		subtype = "dagger",
		description = "A crude dagger.",
		tradeable = true,
		craft = Craft(
			skill = CraftSkill.WEAPONCRAFTING,
			level = 1,
			items = listOf(
				SimpleItem(code = "copper", quantity = 2),
				SimpleItem(code = "wood", quantity = 1),
			),
			quantity = 1,
		),
	)

	/** A [GameApi] answering the recipe catalog and the craft action, capturing paths and bodies. */
	private fun gameApi(): Pair<GameApi, MutableList<Pair<String, String?>>> {
		val requests = mutableListOf<Pair<String, String?>>()
		val engine = MockEngine { request ->
			val path = request.url.encodedPath.trimStart('/')
			requests += path to (request.body as? TextContent)?.text
			when (path) {
				"items/copper_dagger" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Item.serializer()),
						GameEnvelope(dagger),
					),
				)

				"items/apple" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(Item.serializer()),
						GameEnvelope(dagger.copy(code = "apple", craft = null)),
					),
				)

				"my/Kepo/action/crafting" -> respond(
					json.encodeToString(
						GameEnvelope.serializer(SkillActionData.serializer()),
						GameEnvelope(
							SkillActionData(
								cooldown = Cooldown(
									totalSeconds = 1,
									remainingSeconds = 1,
									startedAt = "2026-12-02T00:00:00Z",
									expiration = "2026-12-02T00:00:01Z",
								),
								details = SkillDetails(xp = 6, items = listOf(Drop(code = "copper_dagger", quantity = 1))),
								character = sampleCharacter(name = "Kepo"),
							),
						),
					),
				)

				else -> error("unexpected path: $path")
			}
		}
		val http = GameApiHttp(GameApiConfig(), json, HttpClient(engine))
		return GameApi(GameApiConfig(), http) to requests
	}

	@Test
	fun `the recipe is resolved from the item catalog`() = runTest {
		val (gameApi, requests) = gameApi()

		val recipe = CraftService(gameApi).recipe("copper_dagger")

		assertEquals(CraftSkill.WEAPONCRAFTING, recipe.skill)
		assertEquals(listOf("items/copper_dagger"), requests.map { it.first })
	}

	@Test
	fun `an item without a recipe fails loudly`() = runTest {
		val (gameApi, _) = gameApi()

		val failure = assertFailsWith<IllegalStateException> { CraftService(gameApi).recipe("apple") }

		assertTrue("not craftable" in failure.message!!, "the failure must say the item is not craftable")
	}

	@Test
	fun `materials scale with the requested quantity`() {
		val service = CraftService(gameApi = GameApi(GameApiConfig(), GameApiHttp(GameApiConfig())))

		val recipe = dagger.craft!!
		val materials = service.materials(recipe, quantity = 3)

		assertEquals(
			listOf(SimpleItem(code = "copper", quantity = 6), SimpleItem(code = "wood", quantity = 3)),
			materials,
		)
	}

	@Test
	fun `the workshop code is the craft skill's wire name`() {
		val service = CraftService(gameApi = GameApi(GameApiConfig(), GameApiHttp(GameApiConfig())))

		assertEquals("weaponcrafting", service.workshopCode(dagger.craft!!))
	}

	@Test
	fun `crafting carries the item code and quantity and returns the post-craft character`() = runTest {
		val (gameApi, requests) = gameApi()
		val character = sampleCharacter(name = "Kepo")

		val after = CraftService(gameApi).craft(character, "copper_dagger", quantity = 2)

		assertEquals(listOf("my/Kepo/action/crafting"), requests.map { it.first })
		assertEquals("""{"code":"copper_dagger","quantity":2}""", requests.single().second)
		assertEquals("Kepo", after.name)
	}
}
