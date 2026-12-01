package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Named favourite lists (parity batch 3, item 8): limits, order, missing channels, export/import. */
@RunWith(RobolectricTestRunner::class)
class FavouriteListsTest {
	private fun ch(id: String, name: String, tvg: String = "") =
		Channel("src1", id, name, "Group", "http://example.invalid/$id", tvg)

	@Test fun createValidatesNameAndDuplicates() {
		val one = FavouriteLists.create(emptyList(), "Films")
		assertEquals(1, one.size)
		try { FavouriteLists.create(one, "films"); fail("duplicate accepted") } catch (_: IllegalArgumentException) { }
		try { FavouriteLists.create(one, "  "); fail("blank accepted") } catch (_: IllegalArgumentException) { }
	}

	@Test fun addMoveRemoveKeepsOrder() {
		var lists = FavouriteLists.create(emptyList(), "Films")
		val id = lists.first().id
		lists = FavouriteLists.add(lists, id, ch("a", "Alpha"))
		lists = FavouriteLists.add(lists, id, ch("b", "Beta"))
		lists = FavouriteLists.add(lists, id, ch("a", "Alpha"))
		assertEquals(2, lists.first().entries.size)
		lists = FavouriteLists.move(lists, id, lists.first().entries[1].key, -1)
		assertEquals("Beta", lists.first().entries[0].name)
		lists = FavouriteLists.removeEntry(lists, id, lists.first().entries[0].key)
		assertEquals(listOf("Alpha"), lists.first().entries.map { it.name })
	}

	@Test fun resolveKeepsMissingChannels() {
		var lists = FavouriteLists.create(emptyList(), "Films")
		val id = lists.first().id
		lists = FavouriteLists.add(lists, id, ch("a", "Alpha"))
		lists = FavouriteLists.add(lists, id, ch("gone", "Gone"))
		val resolved = FavouriteLists.resolve(lists.first(), listOf(ch("a", "Alpha")))
		assertEquals(2, resolved.size)
		assertEquals("Alpha", resolved[0].second?.name)
		assertNull(resolved[1].second)
	}

	@Test fun relinkReplacesInPlace() {
		var lists = FavouriteLists.create(emptyList(), "Films")
		val id = lists.first().id
		lists = FavouriteLists.add(lists, id, ch("a", "Alpha"))
		lists = FavouriteLists.add(lists, id, ch("gone", "Gone"))
		val oldKey = lists.first().entries[1].key
		lists = FavouriteLists.relink(lists, id, oldKey, ch("new", "New"))
		assertEquals(listOf("Alpha", "New"), lists.first().entries.map { it.name })
	}

	@Test fun exportHasNoUrlsOrLogins() {
		var lists = FavouriteLists.create(emptyList(), "Films")
		val id = lists.first().id
		lists = FavouriteLists.add(lists, id, ch("a", "Alpha", "alpha.tv"))
		val json = FavouriteLists.exportJson(lists.first(), listOf(ch("a", "Alpha", "alpha.tv")))
		assertTrue(json.contains(FavouriteLists.FORMAT))
		assertTrue(!json.contains("example.invalid"))
		assertTrue(!json.contains("alpha.tv"))
		val parsed = FavouriteLists.parseExport(json)
		assertEquals("Films", parsed.name)
		assertEquals(1, parsed.entries.size)
	}

	@Test fun importMatchesByGuideThenNameAndKeepsUnmatched() {
		val exported = FavouriteLists.parseExport(
			"""{"format":"${FavouriteLists.FORMAT}","name":"X","entries":[
			{"name":"Alpha","key":"${"0".repeat(64)}","guide":"${FavouriteLists.guideKey(ch("z", "Zed", "alpha.tv"))}"},
			{"name":"Beta","key":"${"1".repeat(64)}","guide":""},
			{"name":"Ghost","key":"${"2".repeat(64)}","guide":""}]}""",
		)
		val local = listOf(ch("a", "Alpha", "alpha.tv"), ch("b", "Beta"))
		val matched = FavouriteLists.matchImported(exported.entries, local)
		assertEquals(3, matched.size)
		assertEquals(GuideAssign.key(local[0]), matched[0].key)
		assertEquals(GuideAssign.key(local[1]), matched[1].key)
		assertEquals("2".repeat(64), matched[2].key)
	}

	@Test fun parseRejectsForeignFiles() {
		try { FavouriteLists.parseExport("""{"format":"other","name":"X","entries":[]}"""); fail("accepted") }
		catch (_: Exception) { }
	}

	@Test fun safeNameDropsAddresses() {
		assertEquals("", FavouriteLists.safeName("http://example.invalid/x"))
		assertEquals("Alpha", FavouriteLists.safeName("Alpha"))
	}
}
