package com.tellenn.artifacts.advisor

import com.tellenn.artifacts.api.GameApiException
import kotlinx.coroutines.runBlocking
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * The advisor endpoint (roadmap #24), under `/advisor`:
 *
 * - `POST /advisor/crafts` `{monster, character?, maxSetSize?, craftableNow?, seed?}`
 *   searches the crew's craftable items for a solo-fight loadout that beats the
 *   monster and returns the ranked report ([AdvisorReportView]).
 *
 * Read-only: free game reads and local simulations only, never a game action.
 * The search is CPU-bound, so the request thread blocks while it runs (like the
 * simulation endpoint).
 */
@RestController
@RequestMapping("/advisor")
class AdvisorController(
	private val advisor: CraftAdvisorService,
) {

	@PostMapping("/crafts")
	fun advise(@RequestBody query: AdvisorQuery): AdvisorReportView = try {
		query.validated()
		runBlocking { advisor.advise(query) }
	} catch (invalid: IllegalArgumentException) {
		throw ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.message)
	} catch (failed: GameApiException) {
		throw ResponseStatusException(
			if (failed.statusCode == HttpStatus.NOT_FOUND.value()) HttpStatus.NOT_FOUND else HttpStatus.BAD_GATEWAY,
			failed.message,
		)
	}
}
