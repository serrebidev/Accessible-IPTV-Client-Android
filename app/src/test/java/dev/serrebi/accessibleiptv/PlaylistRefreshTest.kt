package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Automatic playlist refresh timing: on start, then every three hours. */
class PlaylistRefreshTest {
	private val h = 3_600_000L

	@Test fun intervalIsThreeHours() = assertEquals(3 * h, PlaylistRefresh.INTERVAL_MS)

	@Test fun neverRefreshedIsDue() {
		assertTrue(PlaylistRefresh.isDue(0, 1_000))
		assertEquals(0, PlaylistRefresh.delayMs(0, 1_000))
	}

	@Test fun dueExactlyAtThreeHours() {
		assertFalse(PlaylistRefresh.isDue(1_000, 1_000 + 3 * h - 1))
		assertTrue(PlaylistRefresh.isDue(1_000, 1_000 + 3 * h))
	}

	@Test fun delayCountsDownToTheNextRefresh() {
		assertEquals(2 * h, PlaylistRefresh.delayMs(1_000, 1_000 + h))
		assertEquals(0, PlaylistRefresh.delayMs(1_000, 1_000 + 4 * h))
	}
}
