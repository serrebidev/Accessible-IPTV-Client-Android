package dev.serrebi.accessibleiptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Casting protocols (parity batch 4): request building, SSDP/description
 * parsing and control logic against a recording fake HTTP transport. */
@RunWith(RobolectricTestRunner::class)
class CastingTest {
	private class FakeHttp(var getBody: String = "", var postBody: String = "{}") : Casting.Http {
		data class Call(val url: String, val body: String, val type: String, val headers: Map<String, String>)
		val posts = ArrayList<Call>()
		val gets = ArrayList<String>()
		override fun get(url: String): String { gets += url; return getBody }
		override fun post(url: String, body: String, contentType: String, headers: Map<String, String>): String {
			posts += Call(url, body, contentType, headers); return postBody
		}
	}

	@Test fun mSearchMatchesDesktopShape() {
		val msg = Casting.mSearch("roku:ecp")
		assertTrue(msg.startsWith("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"))
		assertTrue(msg.contains("MAN: \"ssdp:discover\"\r\n"))
		assertTrue(msg.contains("ST: roku:ecp\r\n"))
	}

	@Test fun ssdpReplyParsingAndKindGrouping() {
		val dlna = Casting.parseSsdpResponse("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.5:9197/dmr.xml\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n")
		val sonos = Casting.parseSsdpResponse("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.6:1400/xml/device_description.xml\r\nST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n")
		val roku = Casting.parseSsdpResponse("HTTP/1.1 200 OK\r\nLocation: http://192.168.1.7:8060/\r\nST: roku:ecp\r\n\r\n")
		assertTrue(Casting.parseSsdpResponse("NOTIFY * HTTP/1.1\r\nLOCATION: http://x/\r\n").isEmpty())
		val grouped = Casting.locationsByKind(listOf(
			Casting.Kind.DLNA to dlna, Casting.Kind.SONOS to sonos, Casting.Kind.ROKU to roku,
			Casting.Kind.DLNA to sonos, // Sonos also answering the renderer search stays Sonos only
		))
		assertEquals(listOf("http://192.168.1.5:9197/dmr.xml"), grouped[Casting.Kind.DLNA])
		assertEquals(listOf("http://192.168.1.6:1400/xml/device_description.xml"), grouped[Casting.Kind.SONOS])
		assertEquals(listOf("http://192.168.1.7:8060/"), grouped[Casting.Kind.ROKU])
	}

	private val description = """<?xml version="1.0"?>
		<root><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
		<friendlyName>Living Room TV</friendlyName><manufacturer>Acme</manufacturer>
		<serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
		<controlURL>/upnp/control/AVTransport1</controlURL></service>
		<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
		<controlURL>/upnp/control/RenderingControl1</controlURL></service></serviceList></device></root>"""

	@Test fun descriptionParsingResolvesControlUrl() {
		val d = Casting.parseDescription("http://192.168.1.5:9197/dmr.xml", description)!!
		assertEquals("Living Room TV", d.name)
		assertEquals("http://192.168.1.5:9197/upnp/control/AVTransport1", d.avTransportControlUrl)
		assertFalse(d.isSonos)
		assertEquals(null, Casting.parseDescription("http://x/d.xml", "<root><device><friendlyName>No AV</friendlyName></device></root>"))
		val sonos = Casting.parseDescription("http://192.168.1.6:1400/xml/device_description.xml",
			description.replace("MediaRenderer:1", "ZonePlayer:1"))!!
		assertTrue(sonos.isSonos)
		assertEquals("http://192.168.1.6:1400/MediaRenderer/AVTransport/Control", Casting.sonosControlUrl("192.168.1.6"))
	}

	@Test fun dlnaPlaySendsSetUriThenPlay() {
		val http = FakeHttp()
		val tv = Casting.Device(Casting.Kind.DLNA, "TV", "http://192.168.1.5:9197/upnp/control/AVTransport1")
		Casting.play(http, tv, "http://provider.example/live.m3u8", "News & Weather")
		assertEquals(2, http.posts.size)
		assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"", http.posts[0].headers["SOAPACTION"])
		assertTrue(http.posts[0].body.contains("<CurrentURI>http://provider.example/live.m3u8</CurrentURI>"))
		assertTrue(http.posts[0].body.contains("News &amp;amp; Weather")) // DIDL title escaped, then whole DIDL escaped again
		assertTrue(http.posts[0].body.contains("application/vnd.apple.mpegurl"))
		assertTrue(http.posts[1].body.contains("<u:Play"))
		Casting.pause(http, tv); Casting.stop(http, tv)
		assertTrue(http.posts[2].body.contains("<u:Pause"))
		assertTrue(http.posts[3].body.contains("<u:Stop"))
	}

	@Test fun sonosDidlIsMusicTrack() {
		val didl = Casting.didl("http://x/a.mp3", "Radio", "audio/mpeg", sonos = true)
		assertTrue(didl.contains("object.item.audioItem.musicTrack"))
		assertTrue(Casting.didl("http://x/v", "TV", "video/mp2t", sonos = false).contains("object.item.videoItem"))
	}

	@Test fun rokuLaunchAndTsRefusal() {
		val http = FakeHttp()
		val roku = Casting.Device(Casting.Kind.ROKU, "Roku", "http://192.168.1.7:8060")
		assertEquals("http://192.168.1.7:8060", Casting.rokuBase("http://192.168.1.7:8060/"))
		Casting.play(http, roku, "http://provider.example/film.mp4", "Film")
		assertTrue(http.posts[0].url.startsWith("http://192.168.1.7:8060/launch/2213?t=v&u="))
		assertTrue(http.posts[0].url.contains("videoFormat=mp4"))
		try {
			Casting.play(http, roku, "http://provider.example/live.ts", "Live")
			throw AssertionError("Roku must refuse MPEG-TS")
		} catch (e: java.io.IOException) { assertEquals("roku_ts", e.message) }
		Casting.stop(http, roku)
		assertEquals("http://192.168.1.7:8060/keypress/Home", http.posts.last().url)
		assertEquals("Bedroom", Casting.rokuName("<device-info><friendly-device-name>Bedroom</friendly-device-name></device-info>"))
	}

	@Test fun kodiRpcFlow() {
		val http = FakeHttp(postBody = "{\"result\":[{\"playerid\":0}]}")
		val kodi = Casting.Device(Casting.Kind.KODI, "Kodi", "http://192.168.1.8:8080")
		assertEquals("http://192.168.1.8:8080", Casting.kodiBase("192.168.1.8.", 8080))
		Casting.play(http, kodi, "http://provider.example/live.ts", "Live")
		assertTrue(http.posts[0].body.contains("\"method\":\"Player.Open\""))
		// org.json escapes "/" in string values under Robolectric; unescape before comparing.
		assertTrue(http.posts[0].body.replace("\\/", "/").contains("http://provider.example/live.ts"))
		Casting.stop(http, kodi)
		assertTrue(http.posts.any { it.body.contains("Player.GetActivePlayers") })
		assertTrue(http.posts.any { it.body.contains("\"method\":\"Player.Stop\"") && it.body.contains("\"playerid\":0") })
		assertEquals(listOf(0), Casting.kodiPlayerIds("{\"result\":[{\"playerid\":0}]}"))
		try {
			Casting.kodiPlayerIds("{\"error\":{\"message\":\"refused\"}}")
			throw AssertionError("error reply must throw")
		} catch (e: java.io.IOException) { assertTrue(e.message!!.contains("refused")) }
	}

	@Test fun mimeGuessing() {
		assertEquals("application/vnd.apple.mpegurl", Casting.mimeFor("http://x/a.m3u8?token=1"))
		assertEquals("video/mp4", Casting.mimeFor("http://x/a.mp4"))
		assertEquals("video/mp2t", Casting.mimeFor("http://x/live/123.ts"))
		assertEquals("video/mp2t", Casting.mimeFor("http://x/stream|User-Agent=y"))
	}
}
