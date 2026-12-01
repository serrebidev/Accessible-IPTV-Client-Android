package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Recording connection limits: the pure peak rule, and Recorder.schedule / start enforcing it. */
@RunWith(RobolectricTestRunner::class)
class RecordingLimitTest {
	private val app get() = RuntimeEnvironment.getApplication() as App
	private val h = 3_600_000L
	private val now = System.currentTimeMillis() / 60_000 * 60_000
	private fun ch(source: String, id: String) = Channel(source, id, "Ch$id", "G", "http://h/$id.ts")

	@Test fun limitsAreZeroToSixtyFour() {
		assertTrue(RecordingLimits.valid(0)); assertTrue(RecordingLimits.valid(64))
		assertFalse(RecordingLimits.valid(65)); assertFalse(RecordingLimits.valid(-1))
	}

	@Test fun peakCountsOnlyOverlaps() {
		val w = listOf(now to now + h, now + h to now + 2 * h) // back to back, never together
		assertEquals(2, RecordingLimits.peakWith(w, now, now + 2 * h))
		assertEquals(1, RecordingLimits.peakWith(w, now + 2 * h, now + 3 * h))
		val stacked = listOf(now to now + 2 * h, now to now + 2 * h)
		assertEquals(3, RecordingLimits.peakWith(stacked, now, now + 2 * h))
	}

	@Test fun zeroMeansNoLimit() {
		val w = List(70) { now to now + h }
		assertTrue(RecordingLimits.allowed(0, w, now, now + h))
		assertFalse(RecordingLimits.allowed(2, w, now, now + h))
		assertTrue(RecordingLimits.allowedNow(0, 99))
		assertFalse(RecordingLimits.allowedNow(1, 1))
		assertTrue(RecordingLimits.allowedNow(1, 0))
	}

	@Test fun scheduleRefusesPastTheLimitForThatAccountOnly() {
		val ctx = RuntimeEnvironment.getApplication()
		app.prefs.sources = listOf(Source("a", Source.TYPE_M3U, "A", "http://h/a.m3u"), Source("b", Source.TYPE_M3U, "B", "http://h/b.m3u"))
		app.prefs.setRecordingLimit("a", 1)
		assertTrue(Recorder.schedule(ctx, ch("a", "1"), "One", now + h, now + 2 * h))
		assertFalse("a second overlapping recording on account a passes the limit", Recorder.schedule(ctx, ch("a", "2"), "Two", now + h, now + 2 * h))
		assertTrue("a non-overlapping one fits", Recorder.schedule(ctx, ch("a", "2"), "Two", now + 3 * h, now + 4 * h))
		assertTrue("another account is not limited", Recorder.schedule(ctx, ch("b", "1"), "Bee", now + h, now + 2 * h))
		assertEquals(3, Recorder.scheduled(ctx).size)
	}

	@Test fun startRefusesPastTheLimit() {
		val ctx = RuntimeEnvironment.getApplication()
		app.prefs.setRecordingLimit("a", 1)
		Recorder.active["a:1"] = Recorder.Active("a:1", "Ch1", "a:1", now, now + h)
		try {
			assertFalse(Recorder.start(ctx, ch("a", "2"), "Two", now + h))
			assertTrue("recording the channel already recording adds no connection", Recorder.start(ctx, ch("a", "1"), "One", now + h))
		} finally { Recorder.active.clear() }
	}
}
