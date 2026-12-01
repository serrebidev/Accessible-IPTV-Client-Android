package dev.serrebi.accessibleiptv

import java.text.DateFormat
import java.util.Date

object Format {
	fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
	fun date(ms: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
	fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

	/** A playback position or length: "12:34", or "1:02:03" past an hour. */
	fun duration(ms: Long): String {
		val s = (ms.coerceAtLeast(0) / 1000).toInt()
		return if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.US, s / 3600, s % 3600 / 60, s % 60)
		else "%d:%02d".format(java.util.Locale.US, s / 60, s % 60)
	}

	/** A file size for the recording library: "12.34 MB". */
	fun size(bytes: Long): String = "%.2f MB".format(java.util.Locale.US, bytes / 1_048_576.0)

	/** "Title, 18:00 to 18:30" — one phrase a screen reader reads cleanly. */
	fun programme(p: Programme): String = "${p.title}, ${time(p.start)} to ${time(p.stop)}"

	/** Joins phrases with ". " without doubling the stop after times like "8:00 p.m.". */
	fun sentences(parts: List<String>): String =
		parts.filter { it.isNotBlank() }.map { it.trim() }.reduceOrNull { a, b -> "${a.trimEnd('.')}. $b" }.orEmpty()
}
