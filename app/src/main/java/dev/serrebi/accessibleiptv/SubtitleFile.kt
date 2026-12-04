package dev.serrebi.accessibleiptv

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * A loaded SRT or WebVTT file, shown and spoken by the player itself so the desktop's
 * Subtitle Timing can move it either way. Times are milliseconds from the media start.
 */
class SubtitleFile(val cues: List<Cue>) {
	data class Cue(val start: Long, val end: Long, val text: String)

	/** The text on screen at [positionMs] with the timing [delayMs] applied (positive = later), or "". */
	fun at(positionMs: Long, delayMs: Long): String {
		val t = positionMs - delayMs
		return cues.filter { t >= it.start && t < it.end }.joinToString("\n") { it.text }
	}

	companion object {
		/** Desktop Subtitle Timing: up to ten minutes either way, in 500 ms steps. */
		const val MAX_DELAY_MS = 600_000L
		const val DELAY_STEP_MS = 500L
		private const val BOM = 0xFEFF.toChar()

		private val timing = Regex("""((?:\d+:)?\d{1,2}:\d{2}[.,]\d{1,3})\s*-->\s*((?:\d+:)?\d{1,2}:\d{2}[.,]\d{1,3})""")
		private val tags = Regex("""<[^>]*>|\{\\[^}]*}""")

		fun clampDelay(ms: Long) = ms.coerceIn(-MAX_DELAY_MS, MAX_DELAY_MS)

		/** "01:02:03,456", "02:03.456" -> milliseconds. */
		internal fun time(s: String): Long {
			val parts = s.replace(',', '.').split(':')
			val sec = parts.last().split('.')
			val ms = sec.getOrElse(1) { "0" }.padEnd(3, '0').take(3).toLong()
			var total = 0L
			for (p in parts.dropLast(1)) total = total * 60 + p.toLong()
			return (total * 60 + sec[0].toLong()) * 1000 + ms
		}

		/**
		 * Bytes to text (Python PR #53, same approximation as the Rust port): valid UTF-8
		 * short-circuits; otherwise a Hungarian UI plus a double-acute byte (0xD5/0xDB/
		 * 0xF5/0xFB) decodes as windows-1250, and anything else falls back to lossy UTF-8.
		 * Java carries windows-1250 natively, so no table is needed. [language] is the
		 * two-letter UI language, e.g. "hu".
		 */
		fun decode(bytes: ByteArray, language: String): String {
			val strict = Charsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
			runCatching { strict.decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull()?.let { return it }
			val doubleAcute = setOf(0xD5, 0xDB, 0xF5, 0xFB)
			if (language == "hu" && bytes.any { (it.toInt() and 0xFF) in doubleAcute }) {
				return String(bytes, charset("windows-1250"))
			}
			return String(bytes, Charsets.UTF_8)
		}

		/** Parses SRT or WebVTT text; blocks without a timing line (headers, notes) are skipped. */
		fun parse(text: String): SubtitleFile {
			val out = ArrayList<Cue>()
			for (block in text.trimStart(BOM).replace("\r\n", "\n").replace('\r', '\n').split(Regex("\n\\s*\n"))) {
				val lines = block.lines()
				val i = lines.indexOfFirst { timing.containsMatchIn(it) }
				if (i < 0) continue
				val m = timing.find(lines[i])!!
				val body = lines.drop(i + 1).joinToString("\n") { it.replace(tags, "").trim() }.trim()
				if (body.isEmpty()) continue
				val start = time(m.groupValues[1])
				val end = time(m.groupValues[2])
				if (end > start) out += Cue(start, end, body)
			}
			return SubtitleFile(out.sortedBy { it.start })
		}
	}
}
