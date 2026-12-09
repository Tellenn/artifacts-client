package com.tellenn.artifacts.api

import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

/**
 * The game server's wall clock (roadmap #13): the local clock plus an offset
 * learned from `GET /`'s `server_time`, so cooldowns and rate-limit windows are
 * computed on the server's timeline instead of the machine's.
 *
 * The offset is the server time minus the local midpoint of the call that read
 * it — a round trip is split evenly, since the answer was produced halfway
 * between sending and receiving on average. Re-observing adjusts the current
 * offset by the residual, so repeated reads converge instead of resetting.
 *
 * One instance is shared by the [CharacterTimegate]s and the [RateLimitPacer]:
 * a single alignment for every caller.
 */
class ServerClock private constructor(
	private val base: Clock,
	private val offset: AtomicReference<Duration>,
) : Clock() {

	constructor(base: Clock = Clock.systemUTC()) : this(base, AtomicReference(Duration.ZERO))

	override fun getZone(): ZoneId = base.zone

	override fun withZone(zone: ZoneId): Clock = ServerClock(base.withZone(zone), offset)

	override fun instant(): Instant = base.instant().plus(offset.get())

	/** Current alignment to the server; zero until the first observation. */
	fun offset(): Duration = offset.get()

	/**
	 * Aligns from one `GET /` answer: [serverTime] was the server's time when it
	 * replied to a call this clock saw from [startedAt] to [finishedAt] (both
	 * read from [instant], in the same aligned timeline).
	 */
	fun observe(serverTime: Instant, startedAt: Instant, finishedAt: Instant) {
		val midpoint = startedAt.plus(Duration.between(startedAt, finishedAt).dividedBy(2))
		val residual = Duration.between(midpoint, serverTime)
		val aligned = offset.updateAndGet { it.plus(residual) }
		log.info("Server clock aligned: offset {} (this read's residual {}).", aligned, residual)
	}

	private companion object {
		val log = LoggerFactory.getLogger(ServerClock::class.java)
	}
}
