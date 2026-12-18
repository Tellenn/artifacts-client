package com.tellenn.artifacts.advisor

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
 * The advisor route over the real application context, with the service
 * mocked: the HTTP contract (body in, report out, 400/404/502) is what matters
 * here; the search and engine wiring are [CraftAdvisorServiceTest]'s.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdvisorControllerTest @Autowired constructor(
	private val mockMvc: MockMvc,
) {

	@MockitoBean
	private lateinit var advisor: CraftAdvisorService

	private val report = AdvisorReportView(
		query = AdvisorQueryView(monster = "chicken", character = "Cloud", maxSetSize = 2, craftableNow = false),
		seed = 42,
		baselineWinnable = false,
		recommendations = listOf(
			AdvisorRecommendationView(
				rank = 1,
				setSize = 1,
				items = listOf(
					AdvisorItemView(
						code = "iron_sword",
						name = "Iron Sword",
						level = 1,
						slot = "weapon",
						quantity = 1,
						craftableNow = true,
						missingMaterials = emptyMap(),
					),
				),
				battles = 30,
				wins = 30,
				winRate = 100.0,
				meanTurns = 2.0,
			),
		),
		bounds = AdvisorBoundsView(candidates = 1, loadoutsSimulated = 2, maxSetSize = 2, truncated = false),
	)

	@Test
	fun `a valid query is served as the report`() {
		val query = AdvisorQuery(monster = "chicken", seed = 42)
		runBlocking { `when`(advisor.advise(query)).thenReturn(report) }

		mockMvc.post("/advisor/crafts") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"monster":"chicken","seed":42}"""
		}.andExpect {
			status { isOk() }
			content { contentType(MediaType.APPLICATION_JSON) }
			jsonPath("$.query.monster") { value("chicken") }
			jsonPath("$.query.character") { value("Cloud") }
			jsonPath("$.seed") { value(42) }
			jsonPath("$.baselineWinnable") { value(false) }
			jsonPath("$.recommendations[0].items[0].code") { value("iron_sword") }
			jsonPath("$.recommendations[0].winRate") { value(100.0) }
			jsonPath("$.bounds.truncated") { value(false) }
		}
	}

	@Test
	fun `a set size outside the range is rejected with 400`() {
		mockMvc.post("/advisor/crafts") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"monster":"chicken","maxSetSize":9}"""
		}.andExpect {
			status { isBadRequest() }
		}
	}

	@Test
	fun `a body without a monster is rejected with 400`() {
		mockMvc.post("/advisor/crafts") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"character":"Cloud"}"""
		}.andExpect {
			status { isBadRequest() }
		}
	}

	@Test
	fun `an unknown monster is mapped to 404`() {
		val query = AdvisorQuery(monster = "unknown")
		runBlocking { `when`(advisor.advise(query)).thenThrow(GameApiException(statusCode = 404)) }

		mockMvc.post("/advisor/crafts") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"monster":"unknown"}"""
		}.andExpect {
			status { isNotFound() }
		}
	}

	@Test
	fun `a game failure is mapped to 502`() {
		val query = AdvisorQuery(monster = "chicken")
		runBlocking { `when`(advisor.advise(query)).thenThrow(GameApiException(statusCode = 500)) }

		mockMvc.post("/advisor/crafts") {
			contentType = MediaType.APPLICATION_JSON
			content = """{"monster":"chicken"}"""
		}.andExpect {
			status { isBadGateway() }
		}
	}
}
