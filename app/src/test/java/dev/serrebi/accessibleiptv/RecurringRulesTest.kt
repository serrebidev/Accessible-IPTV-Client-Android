package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Record Daily / Weekly / Series expansion and its de-duplication. */
@RunWith(RobolectricTestRunner::class)
class RecurringRulesTest {
	private val day = 86_400_000L
	// A Monday 18:00 local seed, built from Calendar so weekday maths holds in any zone.
	private val seedStart: Long = java.util.Calendar.getInstance().apply {
		set(java.util.Calendar.DAY_OF_WEEK, java.util.Calendar.MONDAY)
		set(java.util.Calendar.HOUR_OF_DAY, 18); set(java.util.Calendar.MINUTE, 0)
		set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
		if (timeInMillis < System.currentTimeMillis()) add(java.util.Calendar.WEEK_OF_YEAR, 1)
	}.timeInMillis
	private fun p(start: Long, title: String = "News", ch: String = "s:1") = Programme(ch, start, start + 1_800_000L, title)
	private val seed get() = p(seedStart)
	private val candidates get() = listOf(
		seed,
		p(seedStart + day), // Tuesday 18:00
		p(seedStart + 2 * day), // Wednesday 18:00
		p(seedStart + 7 * day), // next Monday 18:00
		p(seedStart + 7 * day + 3_600_000L), // next Monday 19:00
		p(seedStart + day, "Other"), // different title
		p(seedStart + day, "News", "s:2"), // different channel
	)

	@Test fun seriesTakesEveryFutureAiringOfTheTitleOnTheChannel() {
		assertEquals(5, RecurringRules.expand(RecurringRules.Kind.SERIES, seed, candidates).size)
	}

	@Test fun dailyTakesTheSameTimeOnLaterDays() {
		assertEquals(
			listOf(seedStart, seedStart + day, seedStart + 2 * day, seedStart + 7 * day),
			RecurringRules.expand(RecurringRules.Kind.DAILY, seed, candidates).map { it.start },
		)
	}

	@Test fun weeklyTakesTheSameWeekdayAndTime() {
		assertEquals(
			listOf(seedStart, seedStart + 7 * day),
			RecurringRules.expand(RecurringRules.Kind.WEEKLY, seed, candidates).map { it.start },
		)
	}

	@Test fun unseenDropsScheduledRecordingAndRecordedAirings() {
		val airings = RecurringRules.expand(RecurringRules.Kind.SERIES, seed, candidates)
		val scheduled = listOf(Recorder.Scheduled(1, "s:1", "Ch", "News", seedStart + day, seedStart + day + 1_800_000L))
		val recorded = listOf(RecordedEntry("s:1", "News", seedStart + 2 * day, seedStart + 2 * day + 1_800_000L))
		val left = RecurringRules.unseen(airings, scheduled, recordingChannels = setOf("s:1"), recorded = recorded, now = seedStart + 60_000L)
		// Seed is recording now, +1d scheduled, +2d recorded: only the two next-Monday airings remain.
		assertEquals(listOf(seedStart + 7 * day, seedStart + 7 * day + 3_600_000L), left.map { it.start })
	}

	@Test fun recordedHistoryRoundTrips() {
		val ctx = RuntimeEnvironment.getApplication()
		Recorder.noteRecorded(ctx, "s:1", "News", seedStart, seedStart + 1_800_000L)
		assertEquals(listOf(RecordedEntry("s:1", "News", seedStart, seedStart + 1_800_000L)), Recorder.recorded(ctx))
	}

	@Test fun paddingDoesNotHideTheEpisodeRightAfterAScheduledOne() {
		val next = p(seedStart + 1_800_000L)
		val padded = listOf(Recorder.Scheduled(1, "s:1", "Ch", "News", seedStart, seedStart + 1_800_000L + 120_000L))
		assertEquals(listOf(next), RecurringRules.unseen(listOf(seed, next), padded, emptySet(), emptyList(), seedStart - day, 0, 120_000L))
	}

	@Test fun aRunningRecordingGivesUpOnlyItsPaddingToTheNextOne() {
		val min = 60_000L
		// Ends 21:00 plus two minutes; the next programme starts at 21:00.
		assertEquals(100 * min, Recorder.handoverAt(102 * min, 100 * min, 0, 2 * min))
		// The next one starts a minute into the padding.
		assertEquals(101 * min, Recorder.handoverAt(102 * min, 101 * min, 0, 2 * min))
		// Early padding on the next one never cuts the programme that is on.
		assertEquals(100 * min, Recorder.handoverAt(102 * min, 95 * min, 5 * min, 2 * min))
		// Programmes that really overlap, and a recording without an end, are left alone.
		assertEquals(null, Recorder.handoverAt(102 * min, 90 * min, 0, 2 * min))
		assertEquals(null, Recorder.handoverAt(0, 100 * min, 0, 2 * min))
	}

	@Test fun recordingsScheduledInTheSameMillisecondKeepTheirOwnIds() {
		val ctx = RuntimeEnvironment.getApplication()
		val ch = Channel("s", "ids", "Ch", "", "http://h/1.ts")
		repeat(20) { Recorder.schedule(ctx, ch, "Show", seedStart + it * day, seedStart + it * day + 1_800_000L) }
		assertEquals(20, Recorder.scheduled(ctx).filter { it.channelKey == ch.key }.map { it.id }.toSet().size)
	}
}
