package dev.serrebi.accessibleiptv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Programme Guide by Time: the typed date/time parse, and Epg.atTime filtering. */
@RunWith(RobolectricTestRunner::class)
class GuideByTimeTest {
	private val server = FakeServer()
	private val app get() = RuntimeEnvironment.getApplication() as App
	private val epg get() = app.epg
	private val now = System.currentTimeMillis() / 60_000 * 60_000
	private val h = 3_600_000L

	@After fun stop() = server.close()

	@Test fun parseAcceptsTypedDateAndTimeOnly() {
		val at = GuideByTime.parse("2026-12-25", "18:30")
		assertEquals(
			java.util.Calendar.getInstance().apply { set(2026, 11, 25, 18, 30, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis,
			at,
		)
		assertNull(GuideByTime.parse("25/12/2026", "18:30"))
		assertNull(GuideByTime.parse("2026-02-30", "18:30"))
		assertNull(GuideByTime.parse("2026-12-25", "25:00"))
		assertNull(GuideByTime.parse("", ""))
	}

	private fun t(ms: Long) = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").format(Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC)) + " +0000"

	@Test fun atTimeListsWhatIsOnThenAndCanKeepFavouritesOnly() {
		val bbc = Channel("s", "BBC One", "BBC One", "G", "http://h/1.ts", tvgId = "bbc1.uk")
		val itv = Channel("s", "ITV", "ITV", "G", "http://h/2.ts", tvgId = "itv.uk")
		server.text("/g.xml", buildString {
			append("<?xml version=\"1.0\"?><tv>")
			append("<channel id=\"bbc1.uk\"><display-name>BBC One</display-name></channel>")
			append("<channel id=\"itv.uk\"><display-name>ITV</display-name></channel>")
			append("<programme start=\"${t(now - h)}\" stop=\"${t(now + h)}\" channel=\"bbc1.uk\"><title>Morning</title></programme>")
			append("<programme start=\"${t(now + 2 * h)}\" stop=\"${t(now + 3 * h)}\" channel=\"bbc1.uk\"><title>Evening</title></programme>")
			append("<programme start=\"${t(now + 2 * h)}\" stop=\"${t(now + 3 * h)}\" channel=\"itv.uk\"><title>Film</title></programme>")
			append("</tv>")
		})
		epg.import(listOf(server.url + "/g.xml"), listOf(bbc, itv), now - 24 * h, now + 48 * h) {}
		assertEquals(listOf("Morning"), epg.atTime(listOf(bbc, itv), now).map { it.first.title })
		assertEquals(listOf("Evening", "Film"), epg.atTime(listOf(bbc, itv), now + 2 * h).map { it.first.title })
		assertEquals(listOf("Evening"), epg.atTime(listOf(bbc, itv), now + 2 * h, favouritesOnly = true, favourites = setOf(bbc.key)).map { it.first.title })
		assertTrue(epg.atTime(listOf(bbc, itv), now + 5 * h).isEmpty())
	}
}
