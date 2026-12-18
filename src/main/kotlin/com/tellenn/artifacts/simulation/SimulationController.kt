package com.tellenn.artifacts.simulation

import com.tellenn.artifacts.api.GameApiException
import kotlinx.coroutines.runBlocking
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * The simulation endpoint (roadmap #19), under `/simulation`:
 *
 * - `POST /simulation/local` `{character, monster, runs?, seed?, includeLogs?,
 *   gear?, potions?}` runs the local Monte-Carlo battle engine and returns the
 *   aggregated report ([SimulationView]).
 *
 * The front-end owns the loadout choice (best bank gear for the monster, or a
 * hand-picked one) and sends it in the body; this API only simulates it. The
 * batch is CPU-bound and makes no game action call, so the request thread
 * blocks while it runs (like the report API's free reads).
 */
@RestController
@RequestMapping("/simulation")
class SimulationController(
	private val simulations: SimulationService,
	private val gearPlans: GearPlanService,
) {

	@PostMapping("/local")
	fun simulateLocally(@RequestBody request: SimulationRequest): SimulationView = try {
		request.validated()
		runBlocking { simulations.simulate(request) }
	} catch (invalid: IllegalArgumentException) {
		throw ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.message)
	} catch (failed: GameApiException) {
		throw ResponseStatusException(
			if (failed.statusCode == HttpStatus.NOT_FOUND.value()) HttpStatus.NOT_FOUND else HttpStatus.BAD_GATEWAY,
			failed.message,
		)
	}

	/**
	 * The bank gear plan for one character against one monster: a read-only
	 * ranking the front uses to edit the loadout or take the best set in one
	 * click. No simulation and no game action run here.
	 */
	@PostMapping("/gear-plan")
	fun gearPlan(@RequestBody request: GearPlanRequest): GearPlanView = try {
		request.validated()
		runBlocking { gearPlans.plan(request.characterName, request.monsterCode) }
	} catch (invalid: IllegalArgumentException) {
		throw ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.message)
	} catch (failed: GameApiException) {
		throw ResponseStatusException(
			if (failed.statusCode == HttpStatus.NOT_FOUND.value()) HttpStatus.NOT_FOUND else HttpStatus.BAD_GATEWAY,
			failed.message,
		)
	}
}
