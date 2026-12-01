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

	private val rows = listOf(PlaybackQueue.Entry("u1", "A"), PlaybackQueue.Entry("u2", "B"))

	@Test fun savedQueuesRoundTripSaveLoadDelete() {
		var saved = PlaybackQueue.saveNamed(emptyList(), "  Evening  ", rows)
		assertEquals(listOf("Evening"), saved.map { it.name })
		assertEquals(saved, PlaybackQueue.parseSaved(PlaybackQueue.toJsonSaved(saved)))
		assertEquals(rows, PlaybackQueue.loadNamed(saved, "Evening"))
		saved = PlaybackQueue.deleteNamed(saved, "Evening")
		assertEquals(emptyList<PlaybackQueue.SavedQueue>(), saved)
		assertEquals(null, PlaybackQueue.loadNamed(saved, "Evening"))
	}

	@Test fun savedQueuesReplaceNeedsPermissionAndLoadReplaces() {
		var saved = PlaybackQueue.saveNamed(emptyList(), "News", rows)
		try {
			PlaybackQueue.saveNamed(saved, "news", listOf(PlaybackQueue.Entry("u9", "Z")))
			org.junit.Assert.fail("duplicate name accepted")
		} catch (e: IllegalArgumentException) { assertEquals("exists", e.message) }
		saved = PlaybackQueue.saveNamed(saved, "NEWS", listOf(PlaybackQueue.Entry("u9", "Z")), replace = true)
		assertEquals(1, saved.size)
		// Loading returns exactly the saved rows: the caller replaces the live queue with them.
		assertEquals(listOf("u9"), PlaybackQueue.loadNamed(saved, saved[0].name)!!.map { it.id })
	}

	@Test fun savedQueuesLimitIsThirty() {
		var saved: List<PlaybackQueue.SavedQueue> = emptyList()
		for (i in 1..PlaybackQueue.MAX_SAVED) saved = PlaybackQueue.saveNamed(saved, "Q$i", rows)
		assertEquals(30, saved.size)
		try {
			PlaybackQueue.saveNamed(saved, "Q31", rows)
			org.junit.Assert.fail("31st queue accepted")
		} catch (e: IllegalArgumentException) { assertEquals("full", e.message) }
		// Replacing an existing name still works at the limit.
		saved = PlaybackQueue.saveNamed(saved, "q1", rows, replace = true)
		assertEquals(30, saved.size)
	}

	@Test fun savedQueuesRejectBadNamesAndEmptyQueues() {
		for (bad in listOf("", "   ", "x".repeat(81))) {
			try {
				PlaybackQueue.saveNamed(emptyList(), bad, rows)
				org.junit.Assert.fail("bad name accepted: '$bad'")
			} catch (e: IllegalArgumentException) { assertEquals("bad", e.message) }
		}
		try {
			PlaybackQueue.saveNamed(emptyList(), "Fine", emptyList())
			org.junit.Assert.fail("empty queue accepted")
		} catch (e: IllegalArgumentException) { assertEquals("bad", e.message) }
		// Stored JSON drops invalid names, case-duplicates and empty queues.
		val parsed = PlaybackQueue.parseSaved("""{"Good":[{"id":"u1","name":"A"}],"good":[{"id":"u2","name":"B"}],"Empty":[]}""")
		assertEquals(listOf("Good"), parsed.map { it.name })
	}
}
