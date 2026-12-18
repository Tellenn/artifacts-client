package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.GameApiException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post

/**
 * The simulation route over the real application context, with the service
 * mocked: the HTTP contract (JSON body in, report out, 400 on bad input) is
 * what matters here; the engine wiring is [SimulationServiceTest]'s.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SimulationControllerTest @Autowired constructor(
	private val mockMvc: MockMvc,
) {

	@MockitoBean
	private lateinit var simulations: SimulationService

	@MockitoBean
	private lateinit var gearPlans: GearPlanService

	private val view = SimulationView(
		characterName = "Cloud",
		monsterName = "Chicken",
		battles = 5,
		wins = 4,
		losses = 1,
		winRate = 80.0,
		hpLeftLowest = 10,
		hpLeftMean = 20.0,
		hpLeftHighest = 30,
		turnsToWinMean = 2.0,
		consumablesTaken = 0,
		executionMillis = 12,
		xpMean = 5.0,
		goldMean = 1.5,
		drops = mapOf("chicken_wing" to 2),
		sampleBattle = SampleBattleView(
			won = true,
			turns = 2,
			hpLeft = 20,
			consumablesTaken = 0,
			xp = 5,
			gold = 2,
			drops = mapOf("chicken_wing" to 1),
			log = emptyList(),
		),
		loadout = SimulationLoadoutView(
			slots = listOf(
				LoadoutSlotView(slot = "weapon", code = "iron_sword", name = "Iron Sword", source = LoadoutSource.OVERLAY),
				LoadoutSlotView(slot = "ring2", code = null, name = null, source = LoadoutSource.WORN),
			),
			potions = listOf(PotionStackView(code = "fire_boost_potion", name = "Fire Boost Potion", quantity = 2)),
		),
	)

	@Test
	fun `a valid local simulation is served as the report view`() {
		val request = SimulationRequest(character = "Cloud", monster = "chicken", runs = 5, seed = 7)
		stub(request, view)

		mockMvc.post("/simulation/local") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"character":"Cloud","monster":"chicken","runs":5,"seed":7}"""
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$.characterName") { value("Cloud") }
			jsonPath("$.monsterName") { value("Chicken") }
			jsonPath("$.battles") { value(5) }
			jsonPath("$.wins") { value(4) }
			jsonPath("$.losses") { value(1) }
			jsonPath("$.winRate") { value(80.0) }
			jsonPath("$.executionMillis") { value(12) }
			jsonPath("$.drops.chicken_wing") { value(2) }
			jsonPath("$.sampleBattle.won") { value(true) }
			jsonPath("$.loadout.slots[0].slot") { value("weapon") }
			jsonPath("$.loadout.slots[0].source") { value("OVERLAY") }
			jsonPath("$.loadout.slots[1].source") { value("WORN") }
			jsonPath("$.loadout.potions[0].quantity") { value(2) }
		}
	}

	@Test
	fun `the gear and potion overlays travel in the body`() {
		val request = SimulationRequest(
			character = "Cloud",
			monster = "chicken",
			gear = mapOf("weapon" to "iron_sword"),
			potions = mapOf("fire_boost_potion" to 2),
		)
		stub(request, view)

		mockMvc.post("/simulation/local") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"character":"Cloud","monster":"chicken","gear":{"weapon":"iron_sword"},"potions":{"fire_boost_potion":2}}"""
		}.andExpect {
			status { isOk() }
			jsonPath("$.winRate") { value(80.0) }
		}
	}

	@Test
	fun `an invalid simulation is rejected with 400`() {
		mockMvc.post("/simulation/local") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"character":"Cloud","monster":"chicken","runs":0}"""
		}.andExpect {
			status { isBadRequest() }
		}
	}

	@Test
	fun `a game API failure is mapped to its HTTP status`() {
		val request = SimulationRequest(character = "Nobody", monster = "chicken")
		runBlocking {
			`when`(simulations.simulate(request)).thenThrow(GameApiException(statusCode = 404))
		}

		mockMvc.post("/simulation/local") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"character":"Nobody","monster":"chicken"}"""
		}.andExpect {
			status { isNotFound() }
		}
	}

	@Test
	fun `a body without a monster is rejected with 400`() {
		mockMvc.post("/simulation/local") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"character":"Cloud"}"""
		}.andExpect {
			status { isBadRequest() }
		}
	}

	@Test
	fun `a gear plan is served per slot`() {
		val plan = GearPlanView(
			character = "Cloud",
			monster = "chicken",
			monsterName = "Chicken",
			bankKnown = true,
			slots = listOf(
				GearSlotPlanView(
					slot = "weapon",
					type = "weapon",
					worn = GearOptionView("wooden_stick", "Wooden Stick", 1, 3, 0),
					options = listOf(GearOptionView("iron_sword", "Iron Sword", 5, 24, 1)),
					best = "iron_sword",
				),
			),
		)
		runBlocking { `when`(gearPlans.plan("Cloud", "chicken")).thenReturn(plan) }

		mockMvc.post("/simulation/gear-plan") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"character":"Cloud","monster":"chicken"}"""
		}.andExpect {
			status { isOk() }
			jsonPath("$.bankKnown") { value(true) }
			jsonPath("$.slots[0].best") { value("iron_sword") }
			jsonPath("$.slots[0].options[0].score") { value(24) }
		}
	}

	@Test
	fun `a gear plan without a monster is rejected with 400`() {
		mockMvc.post("/simulation/gear-plan") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"character":"Cloud"}"""
		}.andExpect {
			status { isBadRequest() }
		}
	}

	@Test
	fun `a gear plan for an unknown character is mapped to 404`() {
		runBlocking {
			`when`(gearPlans.plan("Nobody", "chicken")).thenThrow(GameApiException(statusCode = 404))
		}

		mockMvc.post("/simulation/gear-plan") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"character":"Nobody","monster":"chicken"}"""
		}.andExpect {
			status { isNotFound() }
		}
	}

	private fun stub(request: SimulationRequest, result: SimulationView) {
		runBlocking { `when`(simulations.simulate(request)).thenReturn(result) }
	}
}
