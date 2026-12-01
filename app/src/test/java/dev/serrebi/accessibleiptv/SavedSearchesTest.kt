package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Saved programme searches (parity batch 3, item 7): limits, matching, scope, seen tracking. */
@RunWith(RobolectricTestRunner::class)
class SavedSearchesTest {
	private val now = 1_800_000_000_000L
	private fun prog(key: String, title: String, start: Long, desc: String = "") =
		Programme(key, start, start + 1_800_000L, title, desc, "Channel")

	@Test fun newSearchValidatesLength() {
		assertNull(SavedSearches.newSearch("a", false))
		assertNull(SavedSearches.newSearch("x".repeat(101), false))
		assertTrue(SavedSearches.newSearch("ab", false) != null)
	}

	@Test fun normalizeCapsAtThirtyAndDedupes() {
		val rows = (1..40).map { SavedSearches.Search("%032d".format(it), "q$it", false, emptySet()) }
		assertEquals(30, SavedSearches.normalize(rows + rows.first()).size)
	}

	@Test fun matchFindsTitleAndDescriptionOnlyWhenAsked() {
		val s = SavedSearches.Search("a".repeat(32), "news", false, emptySet())
		val progs = listOf(
			prog("k1", "Evening News", now + 3_600_000L),
			prog("k1", "Cooking", now + 5_400_000L, "with the newsreader"),
			prog("k1", "Old News", now - 7_200_000L),
			prog("k1", "Far News", now + 15L * 86_400_000L),
		)
		assertEquals(listOf("Evening News"), SavedSearches.match(s, progs, now).matches.map { it.title })
		val withDesc = s.copy(description = true)
		assertEquals(2, SavedSearches.match(withDesc, progs, now).matches.size)
	}

	@Test fun matchRespectsChannelScope() {
		val s = SavedSearches.Search("b".repeat(32), "film", false, setOf("k2"))
		val progs = listOf(prog("k1", "Film One", now + 1000), prog("k2", "Film Two", now + 1000))
		assertEquals(listOf("Film Two"), SavedSearches.match(s, progs, now).matches.map { it.title })
	}

	@Test fun matchCapsAtFiveHundredAndFlagsTruncation() {
		val s = SavedSearches.Search("c".repeat(32), "show", false, emptySet())
		val progs = (1..600).map { prog("k$it", "Show $it", now + it * 60_000L) }
		val out = SavedSearches.match(s, progs, now)
		assertEquals(500, out.matches.size)
		assertTrue(out.truncated)
	}

	@Test fun identityIsStablePerProgramme() {
		val s = SavedSearches.Search("d".repeat(32), "show", false, emptySet())
		val p = prog("k1", "Show", now + 1000)
		assertEquals(SavedSearches.identity(s, p), SavedSearches.identity(s, p))
		assertFalse(SavedSearches.identity(s, p) == SavedSearches.identity(s, p.copy(start = p.start + 1)))
	}

	@Test fun seenDropsEndedProgrammes() {
		val seen = mapOf("a" to now - 1, "b" to now + 3_600_000L)
		assertEquals(setOf("b"), SavedSearches.normalizeSeen(seen, now).keys)
	}

	@Test fun jsonRoundTrip() {
		val s = SavedSearches.Search("e".repeat(32), "News", true, setOf("k1", "k2"))
		val back = SavedSearches.parse(SavedSearches.toJson(listOf(s)))
		assertEquals(listOf(s), back)
	}
}
