package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Desktop parity: reminders, previous / next episode, subtitle files and timing. */
@RunWith(RobolectricTestRunner::class)
class ParityHardTest {
	private fun ep(n: Int) = Channel("s", "e$n", "Season 1, Episode $n", "Show", "http://x/$n.mp4", kind = Channel.KIND_EPISODE)

	@Test fun episodeNeighboursFollowSeasonOrderAndStopAtTheEnds() {
		val list = listOf(ep(1), ep(2), ep(3))
		assertEquals("s:e3", Episodes.neighbour(list, "s:e2", 1)?.key)
		assertEquals("s:e1", Episodes.neighbour(list, "s:e2", -1)?.key)
		assertNull(Episodes.neighbour(list, "s:e3", 1))
		assertNull(Episodes.neighbour(list, "s:e1", -1))
		// An episode the list does not know leaves playback unchanged.
		assertNull(Episodes.neighbour(list, "s:e9", 1))
	}

	@Test fun srtAndWebVttParseWithTagsStripped() {
		val srt = 0xFEFF.toChar() + "1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hello</i>\r\nthere\r\n\r\n2\r\n01:00:00,000 --> 01:00:02,250\r\n{\\an8}Top\r\n"
		val f = SubtitleFile.parse(srt)
		assertEquals(2, f.cues.size)
		assertEquals(SubtitleFile.Cue(1_500, 3_000, "Hello\nthere"), f.cues[0])
		assertEquals(3_600_000L, f.cues[1].start)
		assertEquals("Top", f.cues[1].text)
		val vtt = SubtitleFile.parse("WEBVTT\n\nNOTE skipped\n\n00:02.000 --> 00:04.500 align:start\nLine\n")
		assertEquals(listOf(SubtitleFile.Cue(2_000, 4_500, "Line")), vtt.cues)
	}

	@Test fun hungarianLegacySubtitlesDecodeWindows1250() {
		// Python PR #53, same approximation as the Rust port: a Hungarian UI plus a
		// double-acute byte decodes as windows-1250; valid UTF-8 is untouched.
		val bytes = "Ő is eljött.".toByteArray(charset("windows-1250"))
		assertEquals("Ő is eljött.", SubtitleFile.decode(bytes, "hu"))
		assertEquals("Ő is eljött.", SubtitleFile.decode("Ő is eljött.".toByteArray(Charsets.UTF_8), "hu"))
		assertTrue(SubtitleFile.decode(bytes, "en").contains('\uFFFD'))
	}

	@Test fun subtitleTimingMovesTextEitherWayAndIsClamped() {
		val f = SubtitleFile(listOf(SubtitleFile.Cue(10_000, 12_000, "A")))
		assertEquals("A", f.at(11_000, 0))
		assertEquals("", f.at(11_000, 2_000)) // later: not yet
		assertEquals("A", f.at(12_500, 2_000))
		assertEquals("A", f.at(9_000, -2_000)) // earlier
		assertEquals(600_000L, SubtitleFile.clampDelay(900_000))
		assertEquals(-600_000L, SubtitleFile.clampDelay(-900_000))
	}

	@Test fun remindersSurviveDamagedEntriesAndDropEndedProgrammes() {
		val now = 1_000_000L
		val json = """[{"k":"s:1","c":"One","t":"News","s":2000000,"e":3000000},{"broken":true},""" +
			"""{"k":"s:2","c":"Two","t":"Old","s":100,"e":200},{"k":"s:3","c":"Three","t":"Film","s":1500000,"e":2500000}]"""
		val list = Reminders.parse(json, now)
		assertEquals(listOf("Film", "News"), list.map { it.title })
		assertEquals(Reminders.parse("not json", now), emptyList<Reminders.Reminder>())
	}

	@Test fun aReminderIsAddedOnceAndCancelled() {
		val c = RuntimeEnvironment.getApplication()
		val ch = Channel("s", "1", "One", "G", "http://x/1.ts")
		val start = System.currentTimeMillis() + 3_600_000
		val p = Programme(ch.key, start, start + 1_800_000, "News")
		assertTrue(Reminders.add(c, p, ch))
		assertTrue(Reminders.add(c, p, ch))
		assertEquals(1, Reminders.all(c).size)
		assertTrue(Reminders.has(c, ch.key, start))
		Reminders.cancel(c, Reminders.all(c).single())
		assertFalse(Reminders.has(c, ch.key, start))
		// A programme already started cannot get a reminder.
		assertFalse(Reminders.add(c, p.copy(start = System.currentTimeMillis() - 1), ch))
	}
}
