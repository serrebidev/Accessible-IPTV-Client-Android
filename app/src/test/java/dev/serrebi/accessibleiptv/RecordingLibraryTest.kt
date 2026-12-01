package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Recording library tools + playback queue (parity batch 3, item 5). */
@RunWith(RobolectricTestRunner::class)
class RecordingLibraryTest {
	private fun item(id: String, name: String, added: Long, size: Long, trashed: Boolean = false) =
		RecordingLibrary.Item(id, name, name, added, size, trashed)

	@Test fun renameIsDisplayOnlyAndValidated() {
		assertEquals("New Title", RecordingLibrary.cleanTitle("  New Title "))
		try { RecordingLibrary.cleanTitle(""); fail("blank accepted") } catch (_: IllegalArgumentException) { }
		try { RecordingLibrary.cleanTitle("x".repeat(241)); fail("long accepted") } catch (_: IllegalArgumentException) { }
		val it = item("u1", "file.ts", 100, 10)
		assertEquals("New Title", RecordingLibrary.displayTitle(it, mapOf("u1" to "New Title")))
		assertEquals("file.ts", RecordingLibrary.displayTitle(it, emptyMap()))
	}

	@Test fun searchMatchesTitleAndFileName() {
		val items = listOf(item("u1", "news.ts", 1, 1), item("u2", "film.ts", 2, 2))
		val titles = mapOf("u2" to "Evening News")
		assertEquals(listOf("u2"), RecordingLibrary.search(items, titles, "evening").map { it.id })
		assertEquals(listOf("u1"), RecordingLibrary.search(items, titles, "news.ts").map { it.id })
		assertEquals(2, RecordingLibrary.search(items, titles, "").size)
	}

	@Test fun sortsByDateTitleAndSize() {
		val items = listOf(item("u1", "b.ts", 100, 30), item("u2", "a.ts", 300, 10), item("u3", "c.ts", 200, 20))
		assertEquals(listOf("u2", "u3", "u1"), RecordingLibrary.sort(items, emptyMap(), RecordingLibrary.Sort.DATE).map { it.id })
		assertEquals(listOf("u2", "u1", "u3"), RecordingLibrary.sort(items, emptyMap(), RecordingLibrary.Sort.TITLE, descending = false).map { it.id })
		assertEquals(listOf("u1", "u3", "u2"), RecordingLibrary.sort(items, emptyMap(), RecordingLibrary.Sort.SIZE).map { it.id })
	}

	@Test fun trashVisibilitySplitsTheList() {
		val items = listOf(item("u1", "a.ts", 1, 1), item("u2", "b.ts", 2, 2, trashed = true))
		assertEquals(listOf("u1"), RecordingLibrary.visible(items, false).map { it.id })
		assertEquals(listOf("u2"), RecordingLibrary.visible(items, true).map { it.id })
	}

}
