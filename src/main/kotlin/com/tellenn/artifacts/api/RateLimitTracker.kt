package com.tellenn.artifacts.api

import io.ktor.http.Headers
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

/** Where a rate-limit snapshot came from. */
enum class RateLimitSource {
	/** The `X-RateLimit-*` headers of any game response. */
	OBSERVED_HEADERS,

	/** The dedicated `GET /my/rates` read (account scope), used only when nothing was ever observed. */
	ACCOUNT_RATES,
}

/**
 * The complete set of windows from one observation. Replaced wholesale, never
 * merged window by window: windows reset independently, so a merge would show
 * a combination that never existed upstream.
 */
data class RateLimitSnapshot(
	val windows: List<RateLimitWindow>,
	val observedAt: Instant,
	val source: RateLimitSource,
) {
	fun window(name: String): RateLimitWindow? = windows.firstOrNull { it.window == name }
}

/**
 * The newest rate-limit snapshot of the process (roadmap #24), fed for free by
 * every game response in [GameApiHttp] and read by the report API. In memory
 * only: a restart forgets it and re-learns it from the next response.
 */
class RateLimitTracker {

	private val latest = AtomicReference<RateLimitSnapshot?>(null)

	/** Records a response's headers; a response with no complete window is ignored. */
	fun observe(headers: Headers, at: Instant) {
		val windows = RateLimitHeaders.parse(headers)
		if (windows.isEmpty()) return
		latest.set(RateLimitSnapshot(windows, at, RateLimitSource.OBSERVED_HEADERS))
	}

	/** Records the account-scope windows of a `GET /my/rates` read. */
	fun recordUpstream(windows: List<RateLimitWindow>, at: Instant) {
		if (windows.isEmpty()) return
		latest.set(RateLimitSnapshot(windows, at, RateLimitSource.ACCOUNT_RATES))
	}

	/** The last complete snapshot, or null before anything was observed. */
	fun current(): RateLimitSnapshot? = latest.get()
}
