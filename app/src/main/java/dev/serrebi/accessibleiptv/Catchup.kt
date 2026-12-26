package dev.serrebi.accessibleiptv

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Catch-up (archive) URLs, ported from the desktop client's rules. */
object Catchup {
	private val tokens = listOf(
		"\${start}" to "start", "\${timestamp}" to "lutc", "\${duration}" to "duration", "\${end}" to "end",
		"{utc}" to "start", "{lutc}" to "lutc", "{utcstart}" to "start", "{utcend}" to "end",
		"{duration}" to "duration", "{S}" to "start", "{E}" to "end", "{L}" to "lutc", "{D}" to "duration",
		"{Y}" to "Y", "{m}" to "m", "{d}" to "d", "{H}" to "H", "{M}" to "M",
		"{y}" to "eY", "{e}" to "ed", "{h}" to "eH", "{i}" to "eM",
	)
	private val xtreamLive = Regex("""^/(?:live/)?([^/]+)/([^/]+)/(\d+)(?:\.[A-Za-z0-9]+)?$""")
	private val tokenFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd:HH-mm")

	/** The largest archive window Python's `timedelta.max.days` allows. */
	const val MAX_ARCHIVE_DAYS = 999_999_999L

	/**
	 * Port of `_archive_window_days` (Python PR #54): a plain number of days, or null when
	 * the value is unusable — absent, non-numeric, non-finite (`inf`/`nan`), or too large
	 * for the integer range. Negative counts clamp to 0 (outside for any past programme).
	 */
	fun archiveWindowDays(value: String?): Long? {
		val parsed = value?.trim()?.toDoubleOrNull() ?: return null
		if (!parsed.isFinite()) return null
		if (parsed < -9_223_372_036_854_775_808.0 || parsed >= 9_223_372_036_854_775_808.0) return null
		return parsed.toLong().coerceIn(0, MAX_ARCHIVE_DAYS)
	}

	/**
	 * True when [startMs] is inside the channel's archive window (no window = allowed).
	 * `catchup-days` wins over `timeshift`; either one present but unusable means no
	 * limit, while a present "0" means no archive at all (Python PR #54).
	 */
	fun withinWindow(ch: Channel, startMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
		val days = archiveWindowDays(ch.attrs["catchup-days"]) ?: archiveWindowDays(ch.attrs["timeshift"]) ?: return true
		return startMs >= nowMs - days * 86_400_000L
	}

	/**
	 * The window shifted by the archive offset (Python PR #56): the offset applies to
	 * BOTH endpoints or not at all — a non-finite offset, one whose millisecond shift
	 * leaves the Long range, or a shift that would overflow either endpoint keeps the
	 * entire original window instead of producing a wild URL.
	 */
	fun shiftedWindow(startMs: Long, endMs: Long, offsetHours: Double): Pair<Long, Long> {
		if (!offsetHours.isFinite()) return startMs to endMs
		val offsetDouble = offsetHours * 3_600_000.0
		if (offsetDouble >= 9.223372036854776e18 || offsetDouble <= -9.223372036854776e18) return startMs to endMs
		val offsetMs = offsetDouble.toLong()
		val start = runCatching { Math.subtractExact(startMs, offsetMs) }.getOrNull() ?: return startMs to endMs
		val end = runCatching { Math.subtractExact(endMs, offsetMs) }.getOrNull() ?: return startMs to endMs
		return start to end
	}

	/** The archive URL for a past programme, or null when the channel cannot provide one. */
	fun url(ch: Channel, startMs: Long, endMs: Long, zone: ZoneId = ZoneId.systemDefault(), nowMs: Long = System.currentTimeMillis()): String? {
		val (start, end) = shiftedWindow(startMs, endMs, ch.attrs["catchup-offset"]?.toDoubleOrNull() ?: 0.0)
		val durationMin = maxOf(1L, (endMs - startMs) / 60_000)
		val source = ch.attrs["catchup-source"].orEmpty().trim().ifEmpty { implicitSource(ch) }
		val (base, headerTail) = ch.url.indexOf('|').let { if (it < 0) ch.url to "" else ch.url.substring(0, it) to ch.url.substring(it) }

		if (source.isEmpty()) {
			if (!ch.attrs["catchup"].equals("xc", true)) return null
			val uri = runCatching { java.net.URI(base) }.getOrNull() ?: return null
			val m = xtreamLive.matchEntire(uri.rawPath ?: "") ?: return null
			val (user, pass, id) = m.destructured
			val token = wallClock(start, ch, zone).format(tokenFmt)
			val query = uri.rawQuery?.let { "?$it" }.orEmpty()
			return "${uri.scheme}://${uri.rawAuthority}/timeshift/$user/$pass/$durationMin/$token/$id.${ch.attrs[Channel.CATCHUP_EXT] ?: "ts"}$query$headerTail"
		}

		if (tokens.any { it.first in source }) {
			var expanded = source
			for ((t, kind) in tokens) expanded = expanded.replace(t, value(kind, start, end, nowMs, wallClock(start, ch, zone), wallClock(end, ch, zone)))
			// catchup="default": the template is the whole archive URL, not a tail for the live one.
			if (expanded.startsWith("http://", true) || expanded.startsWith("https://", true)) return expanded + headerTail
			if ('?' in base && expanded.startsWith("?")) expanded = "&" + expanded.substring(1)
			return base + expanded + headerTail
		}

		// Path style: <source>/<stream id>/<start>/<duration>/.
		var src = source.trimEnd('/')
		if (!src.substringAfterLast('/').all(Char::isDigit)) {
			val id = base.trimEnd('/').substringAfterLast('/').substringBefore('.')
			if (id.isEmpty()) return null
			src = "$src/$id"
		}
		val startLocal = wallClock(start, ch, zone)
		val type = (ch.attrs["catchup-type"] ?: ch.attrs["catchup"] ?: "xc").lowercase()
		val url = if (type == "flussonic") "$src/${startLocal.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))}-$durationMin.m3u8"
		else "$src/${startLocal.format(tokenFmt)}/$durationMin/"
		return url + headerTail
	}

	/**
	 * `catchup="shift"` names this template (Kodi), as teleelevidenie's OTT Navigator playlist does.
	 * Also the template of a known provider that only sends `timeshift` (Python
	 * `_implicit_catchup_source`): teleelevidenie leaves catchup-source out of its newer playlists.
	 */
	private fun implicitSource(ch: Channel): String {
		val shift = "?utc=\${start}&lutc=\${timestamp}"
		if (ch.attrs["catchup"].equals("shift", true)) return shift
		if (!ch.attrs["catchup"].isNullOrBlank() || (archiveWindowDays(ch.attrs["timeshift"]) ?: 0) <= 0) return ""
		val host = runCatching { java.net.URI(ch.url.substringBefore('|').trim()).host }.getOrNull().orEmpty().lowercase().trimEnd('.')
		return if (host == "teleelevidenie.com" || host.endsWith(".teleelevidenie.com")) shift else ""
	}

	/** Archive start on the provider's clock: "UTC" (Dispatcharr), an IANA zone, else local. */
	private fun wallClock(ms: Long, ch: Channel, zone: ZoneId) = Instant.ofEpochMilli(ms).atZone(
		when (val tz = ch.attrs["catchup-timezone"].orEmpty().trim()) {
			"" -> zone
			"UTC", "GMT", "Z", "Etc/UTC" -> ZoneOffset.UTC
			else -> runCatching { ZoneId.of(tz) }.getOrDefault(zone)
		},
	)

	private fun value(kind: String, start: Long, end: Long, now: Long, s: ZonedDateTime, e: ZonedDateTime): String {
		return when (kind) {
			"start" -> (start / 1000).toString()
			"end" -> (end / 1000).toString()
			"lutc" -> (now / 1000).toString()
			"duration" -> maxOf(1, (end - start) / 1000).toString()
			"Y" -> "%04d".format(s.year); "m" -> "%02d".format(s.monthValue); "d" -> "%02d".format(s.dayOfMonth)
			"H" -> "%02d".format(s.hour); "M" -> "%02d".format(s.minute)
			"eY" -> "%04d".format(e.year); "ed" -> "%02d".format(e.dayOfMonth)
			"eH" -> "%02d".format(e.hour); "eM" -> "%02d".format(e.minute)
			else -> ""
		}
	}
}
