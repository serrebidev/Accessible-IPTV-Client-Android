package dev.serrebi.accessibleiptv

/**
 * Recording connection limits per provider account (a channel's source), ported from the
 * desktop: 0 means no limit, 1 to 64 cap the recordings running or scheduled at once.
 * Pure logic, so the unit tests can pin it.
 */
object RecordingLimits {
	const val MAX = 64

	fun valid(v: Int) = v in 0..MAX

	/** The source (account) a channel key or scheduled recording belongs to. */
	fun sourceOf(channelKey: String) = channelKey.substringBefore(':')

	/** Peak number of [windows] overlapping any point of [start, end), counting the new one. */
	fun peakWith(windows: List<Pair<Long, Long>>, start: Long, end: Long): Int {
		var peak = 1 // the new recording itself
		val points = sortedSetOf(start)
		for ((s, e) in windows) if (s < end && e > start) { points += maxOf(s, start); if (e in (start + 1) until end) points += e }
		for (t in points) {
			val n = 1 + windows.count { (s, e) -> s <= t && e > t }
			if (n > peak) peak = n
		}
		return peak
	}

	/** True when a recording over [start, end) stays within [limit] for its account. */
	fun allowed(limit: Int, windows: List<Pair<Long, Long>>, start: Long, end: Long): Boolean =
		limit <= 0 || peakWith(windows, start, end) <= limit

	/** True when one more recording may start now: fewer than [limit] already running. */
	fun allowedNow(limit: Int, running: Int) = limit <= 0 || running < limit
}

/** Programme Guide by Time input: a local date and time typed as YYYY-MM-DD and HH:MM. */
object GuideByTime {
	fun parse(date: String, time: String): Long? = runCatching {
		val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).apply { isLenient = false }
		f.parse("${date.trim()} ${time.trim()}")?.time
	}.getOrNull()
}
