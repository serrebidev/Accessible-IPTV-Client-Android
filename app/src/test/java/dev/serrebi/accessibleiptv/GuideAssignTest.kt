package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Assign Programme Guide: keying, filtering, override matching and keeping assigned guides on import. */
@RunWith(RobolectricTestRunner::class)
class GuideAssignTest {
	private val app get() = RuntimeEnvironment.getApplication() as App
	private val epg get() = app.epg
	private val server = FakeServer()
	private val now = System.currentTimeMillis() / 60_000 * 60_000
	private val h = 3_600_000L

	@org.junit.After fun stop() = server.close()

	private fun t(ms: Long) = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").format(Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC)) + " +0000"

	private fun xml(channels: Map<String, String>, progs: List<Triple<String, Long, String>>): String = buildString {
		append("<?xml version=\"1.0\"?>\n<tv>\n")
		for ((id, name) in channels) append("<channel id=\"$id\"><display-name>$name</display-name></channel>\n")
		for ((ch, start, title) in progs) append("<programme start=\"${t(start)}\" stop=\"${t(start + h)}\" channel=\"$ch\"><title>$title</title><desc></desc></programme>\n")
		append("</tv>\n")
	}

	private fun ch(name: String, tvg: String = "", source: String = "s") = Channel(source, name, name, "G", "http://h/$name.ts", tvgId = tvg)

	@Test fun keyIsStablePerSourceAndChannel() {
		val a = ch("BBC One", "bbc1.uk")
		assertEquals(64, GuideAssign.key(a).length)
		assertEquals(GuideAssign.key(a), GuideAssign.key(a.copy(url = "http://other/x.ts")))
		assertNotEquals(GuideAssign.key(a), GuideAssign.key(a.copy(sourceId = "other")))
		assertNotEquals(GuideAssign.key(a), GuideAssign.key(ch("BBC Two", "bbc2.uk")))
	}

	@Test fun filterMatchesNameOrIdByWords() {
		val all = listOf("bbc1.uk" to "BBC One", "itv.uk" to "ITV", "bbc2.uk" to "BBC Two")
		assertEquals(all, GuideAssign.filter(all, ""))
		assertEquals(listOf("bbc1.uk" to "BBC One", "bbc2.uk" to "BBC Two"), GuideAssign.filter(all, "bbc"))
		assertEquals(listOf("bbc2.uk" to "BBC Two"), GuideAssign.filter(all, "bbc two"))
		assertEquals(listOf("itv.uk" to "ITV"), GuideAssign.filter(all, "itv.uk"))
	}

	@Test fun assignedGuideWinsAndAutomaticRestores() {
		val bbc = ch("BBC One", "bbc1.uk")
		server.text("/g.xml", xml(mapOf("bbc1.uk" to "BBC One", "itv.uk" to "ITV"),
			listOf(Triple("bbc1.uk", now - h / 2, "Auto"), Triple("itv.uk", now - h / 2, "Assigned"))))
		epg.import(listOf(server.url + "/g.xml"), listOf(bbc, ch("ITV", "itv.uk")), now - 24 * h, now + 48 * h) {}
		assertEquals("Auto", epg.nowNext(bbc, now).now?.title)
		app.prefs.setEpgOverride(bbc, "itv.uk")
		assertEquals("Assigned", epg.nowNext(bbc, now).now?.title)
		assertEquals(listOf("bbc1.uk" to "BBC One", "itv.uk" to "ITV"), epg.guideChannels())
		app.prefs.setEpgOverride(bbc, "")
		assertTrue(app.prefs.epgOverrides.isEmpty())
		assertEquals("Auto", epg.nowNext(bbc, now).now?.title)
	}

	@Test fun assignedGuideIsKeptOnImportEvenWhenNothingMatchesIt() {
		val odd = ch("Odd Name", "odd.tv")
		app.prefs.setEpgOverride(odd, "guide.only")
		server.text("/g.xml", xml(mapOf("guide.only" to "Guide Only"), listOf(Triple("guide.only", now - h / 2, "Kept"))))
		val n = epg.import(listOf(server.url + "/g.xml"), listOf(odd), now - 24 * h, now + 48 * h) {}
		assertEquals(1, n)
		assertEquals("Kept", epg.nowNext(odd, now).now?.title)
	}

	@Test fun missingAssignedGuideMeansNoProgrammes() {
		val bbc = ch("BBC One", "bbc1.uk")
		app.prefs.setEpgOverride(bbc, "gone.uk")
		server.text("/g.xml", xml(mapOf("bbc1.uk" to "BBC One"), listOf(Triple("bbc1.uk", now - h / 2, "Auto"))))
		epg.import(listOf(server.url + "/g.xml"), listOf(bbc), now - 24 * h, now + 48 * h) {}
		assertNull(epg.nowNext(bbc, now).now)
	}

	@Test fun oneDeadGuideAddressDoesNotKeepTheOthersOut() {
		val good = listOf(server.url + "/g.xml")
		server.text("/g.xml", xml(mapOf("bbc1.uk" to "BBC One", "itv.uk" to "ITV"), listOf(Triple("bbc1.uk", now - h / 2, "A"), Triple("itv.uk", now - h / 2, "B"))))
		val channels = listOf(ch("BBC One", "bbc1.uk"), ch("ITV", "itv.uk"))
		val alone = epg.import(good, channels, now - 24 * h, now + 48 * h) {}
		assertEquals(2, alone)
		assertEquals(alone, epg.import(listOf(server.url + "/missing.php") + good, channels, now - 24 * h, now + 48 * h) {})
		org.junit.Assert.assertThrows(java.io.IOException::class.java) { epg.import(listOf(server.url + "/missing.php"), channels, now - 24 * h, now + 48 * h) {} }
	}
}
