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

/** One finished recording, kept so a series rule never schedules the same airing again. */
data class RecordedEntry(val channelKey: String, val title: String, val start: Long, val end: Long)

/**
 * Record Daily / Weekly / Series expansion, ported from the desktop. A rule works from the
 * guide the app already has: Daily takes the same title on the same channel at the same
 * time of day on later days, Weekly the same weekday and time, Series every future airing
 * of the same title on that channel. An airing already scheduled, currently recording, or
 * already recorded is never scheduled again.
 */
object RecurringRules {
	enum class Kind { DAILY, WEEKLY, SERIES }

	private fun sameShow(p: Programme, seed: Programme) =
		p.channelKey == seed.channelKey && p.title.trim().equals(seed.title.trim(), ignoreCase = true)

	private fun timeOfDay(ms: Long): Pair<Int, Int> {
		val cal = java.util.Calendar.getInstance().apply { timeInMillis = ms }
		return cal.get(java.util.Calendar.HOUR_OF_DAY) to cal.get(java.util.Calendar.MINUTE)
	}

	private fun weekDay(ms: Long) = java.util.Calendar.getInstance().apply { timeInMillis = ms }.get(java.util.Calendar.DAY_OF_WEEK)

	/** The airings a rule on [seed] covers, [seed] itself first, in time order. */
	fun expand(kind: Kind, seed: Programme, candidates: List<Programme>): List<Programme> =
		candidates.filter { p ->
			sameShow(p, seed) && p.start >= seed.start && when (kind) {
				Kind.SERIES -> true
				Kind.DAILY -> timeOfDay(p.start) == timeOfDay(seed.start)
				Kind.WEEKLY -> timeOfDay(p.start) == timeOfDay(seed.start) && weekDay(p.start) == weekDay(seed.start)
			}
		}.distinctBy { it.channelKey to it.start }.sortedBy { it.start }

	/** [airings] minus anything already scheduled, currently recording, or already recorded. */
	fun unseen(
		airings: List<Programme>,
		scheduled: List<Recorder.Scheduled>,
		recordingChannels: Set<String>,
		recorded: List<RecordedEntry>,
		now: Long,
		prePadMs: Long = 0,
		postPadMs: Long = 0,
	): List<Programme> = airings.filter { p ->
		// Without its padding: a schedule's extra minutes must not hide the episode right after it.
		scheduled.none { it.channelKey == p.channelKey && it.start + prePadMs < p.stop && it.end - postPadMs > p.start } &&
			!(p.channelKey in recordingChannels && p.start <= now && p.stop > now) &&
			recorded.none { it.channelKey == p.channelKey && it.title.trim().equals(p.title.trim(), ignoreCase = true) && it.start < p.stop && it.end > p.start }
	}
}

/** Programme Guide by Time input: a local date and time typed as YYYY-MM-DD and HH:MM. */
object GuideByTime {
	fun parse(date: String, time: String): Long? = runCatching {
		val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).apply { isLenient = false }
		f.parse("${date.trim()} ${time.trim()}")?.time
	}.getOrNull()
}
