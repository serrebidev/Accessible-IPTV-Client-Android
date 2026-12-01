package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Recording playback queue (parity batch 3, item 5, queue part). */
@RunWith(RobolectricTestRunner::class)
class PlaybackQueueTest {
	@Test fun queueAddDedupesAndEditMovesAndRemoves() {
		var q = PlaybackQueue.add(emptyList(), listOf(PlaybackQueue.Entry("u1", "A"), PlaybackQueue.Entry("u2", "B")))
		q = PlaybackQueue.add(q, listOf(PlaybackQueue.Entry("u1", "A"), PlaybackQueue.Entry("u3", "C")))
		assertEquals(listOf("u1", "u2", "u3"), q.map { it.id })
		q = PlaybackQueue.edit(q, 2, -1)
		assertEquals(listOf("u1", "u3", "u2"), q.map { it.id })
		q = PlaybackQueue.edit(q, 0, null)
		assertEquals(listOf("u3", "u2"), q.map { it.id })
		assertEquals(q, PlaybackQueue.edit(q, 0, -1))
	}

	@Test fun queueJsonRoundTrip() {
		val q = listOf(PlaybackQueue.Entry("u1", "A"))
		assertEquals(q, PlaybackQueue.parse(PlaybackQueue.toJson(q)))
	}
}
