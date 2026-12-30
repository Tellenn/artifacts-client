package com.tellenn.artifacts.pilot.jobs

import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap

/**
 * The resources the world currently exposes no tiles for — an event-only
 * resource whose window closed (e.g. `strange_rocks` outside the "Strange
 * Apparition" hour). Work needing one is deferred (the pool chunk released,
 * the leveling recipe skipped) instead of re-attempted every pass to fail on
 * the same missing tile; a resource comes back through [reopen] when an
 * event window opens again, and the memory resets with the process.
 *
 * **Derived, not stored** — in-memory only, like the pool's chunks: the game
 * server is the persistence layer, and a restart re-learns the state in one
 * failed pass.
 */
@Service
class DeferredResources {

	private val codes = ConcurrentHashMap.newKeySet<String>()

	/** Remember [code]: the world exposes no tiles for it right now. */
	fun defer(code: String) {
		codes.add(code)
	}

	/** Whether [code] is currently deferred. */
	fun isDeferred(code: String): Boolean = code in codes

	/**
	 * Whether nothing is currently deferred — the common case. Callers check
	 * this before any recipe lookup: the guard must stay free (no game API
	 * call) while no event window has closed.
	 */
	fun isEmpty(): Boolean = codes.isEmpty()

	/** The first of [needed] the world currently defers, or null when all are servable. */
	fun deferredAmong(needed: List<String>): String? = needed.firstOrNull { it in codes }

	/**
	 * Forget [reopened]: their tiles are back (an event window opened again),
	 * so deferred chunks and leveling recipes may claim them again.
	 * Over-eager reopens are safe — a pass that finds no tile re-defers the
	 * code.
	 */
	fun reopen(reopened: Collection<String>) {
		if (reopened.isEmpty()) return
		codes.removeAll(reopened.toSet())
	}
}