package com.tellenn.artifacts.report

import com.tellenn.artifacts.api.GameApi
import com.tellenn.artifacts.api.GameApiConfig
import com.tellenn.artifacts.api.RateLimitHeaders
import com.tellenn.artifacts.api.RateLimitSnapshot
import com.tellenn.artifacts.api.RateLimitTracker
import com.tellenn.artifacts.api.RateLimitWindow
import com.tellenn.artifacts.api.ServerClock
import com.tellenn.artifacts.api.model.account.RateLimitScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException

/**
 * The header allowance indicator's read side (roadmap #24): the last
 * rate-limit snapshot with its age, and the only place a dedicated upstream
 * read may happen.
 *
 * The snapshot is fed for free by every game response ([RateLimitTracker]), so
 * this service adds no call while one exists. `GET /my/rates` runs only while
 * nothing has ever been observed, at most once per
 * [RateLimitConfig.refreshInterval] and shared by every viewer (a mutex plus a
 * last-attempt stamp), so the indicator can never loop on the limit it
 * displays. Failures keep the last value; the view never throws.
 */
@Service
class RateLimitReportService(
	private val tracker: RateLimitTracker,
	private val gameApi: GameApi,
	private val gameConfig: GameApiConfig,
	private val config: RateLimitConfig,
	private val clock: ServerClock,
) {

	private val log = LoggerFactory.getLogger(RateLimitReportService::class.java)
	private val refresh = Mutex()
	private val lastAttempt = AtomicReference<Instant?>(null)

	/** The current indicator view: always answers, never throws. */
	suspend fun view(): RateLimitView {
		val now = clock.instant()
		val snapshot = tracker.current() ?: refreshIfNeverObserved(now)
		return snapshot?.toView(now) ?: UNAVAILABLE
	}

	/**
	 * The coalesced fallback: one `/my/rates` read per refresh interval, only
	 * while the tracker is empty, shared by every caller. A caller that waited
	 * for the lock re-checks the snapshot first, so a successful read serves
	 * all of them. Never runs without a token (the test context stays inert).
	 */
	private suspend fun refreshIfNeverObserved(now: Instant): RateLimitSnapshot? = refresh.withLock {
		tracker.current()?.let { return@withLock it }
		if (gameConfig.token.isBlank()) return@withLock null
		val last = lastAttempt.get()
		if (last != null && Duration.between(last, now) < config.refreshInterval) return@withLock null
		lastAttempt.set(now)
		try {
			val rates = gameApi.docs.account.rates()
			tracker.recordUpstream(rates.account.windows(), now)
		} catch (cancelled: CancellationException) {
			throw cancelled
		} catch (failure: Exception) {
			log.warn("Could not read the account rate limits ({}): keeping the last known value.", failure.message)
		}
		tracker.current()
	}

	private fun RateLimitSnapshot.toView(now: Instant): RateLimitView {
		val age = Duration.between(observedAt, now).seconds.coerceAtLeast(0)
		return RateLimitView(
			available = true,
			source = source.name,
			observedAt = observedAt.toString(),
			ageSeconds = age,
			stale = age > config.refreshInterval.seconds,
			windows = windows
				.sortedBy { window ->
					RateLimitHeaders.WINDOWS.indexOf(window.window).let { if (it < 0) Int.MAX_VALUE else it }
				}
				.map { it.toView(now) },
		)
	}

	private fun RateLimitWindow.toView(now: Instant): RateLimitWindowView = RateLimitWindowView(
		window = window,
		limit = limit,
		remaining = remaining,
		resetAt = resetAt.toString(),
		resetInSeconds = Duration.between(now, resetAt).seconds.coerceAtLeast(0),
	)

	/** The account scope's windows, in the canonical order; incomplete ones are skipped. */
	private fun RateLimitScope.windows(): List<RateLimitWindow> = RateLimitHeaders.WINDOWS.mapNotNull { name ->
		val window = when (name) {
			"second" -> second
			"minute" -> minute
			"hour" -> hour
			"day" -> day
			else -> null
		} ?: return@mapNotNull null
		val reset = RateLimitHeaders.resetInstant(window.reset) ?: return@mapNotNull null
		val limit = window.limit.coerceAtLeast(0)
		RateLimitWindow(name, limit, window.remaining.coerceIn(0, limit), reset)
	}

	companion object {
		/** Nothing was ever observed: no number is shown rather than a made-up one. */
		val UNAVAILABLE = RateLimitView(
			available = false,
			source = null,
			observedAt = null,
			ageSeconds = 0,
			stale = false,
			windows = emptyList(),
		)
	}
}
