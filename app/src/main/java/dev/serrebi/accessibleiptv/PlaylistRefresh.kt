package dev.serrebi.accessibleiptv

/**
 * Automatic playlist refresh, as on the desktop: on start, then every three hours
 * while the app runs. Pure timing rules so they can be unit-tested without a clock.
 */
object PlaylistRefresh {
	const val INTERVAL_MS = 3 * 3_600_000L

	/** A refresh is due when none has finished yet, or the last one is at least [INTERVAL_MS] old. */
	fun isDue(lastMs: Long, nowMs: Long): Boolean = lastMs <= 0L || nowMs - lastMs >= INTERVAL_MS

	/** Milliseconds until the next automatic refresh; 0 when one is already due. */
	fun delayMs(lastMs: Long, nowMs: Long): Long = if (isDue(lastMs, nowMs)) 0L else lastMs + INTERVAL_MS - nowMs
}
