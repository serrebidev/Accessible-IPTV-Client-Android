package dev.serrebi.accessibleiptv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Network casting beyond Chromecast, ported from the desktop client's
 * caster_extras.py / caster_devices.py (Caster engine):
 * DLNA/UPnP renderers and Sonos speak SSDP + AVTransport SOAP, Roku speaks
 * SSDP + ECP HTTP, Kodi speaks mDNS (_xbmc-jsonrpc-h) + JSON-RPC HTTP.
 * The stream URL is the provider's own http(s) URL, fetched by the renderer
 * itself, so casting opens no second provider connection on the phone.
 */
object Casting {
	enum class Kind { DLNA, SONOS, ROKU, KODI }

	/** One renderer. [target] is the AVTransport control URL (DLNA/Sonos),
	 * or the base URL (Roku/Kodi). */
	data class Device(val kind: Kind, val name: String, val target: String)

	/** HTTP seam so control logic is unit-testable without a network. */
	interface Http {
		fun get(url: String): String
		fun post(url: String, body: String, contentType: String, headers: Map<String, String> = emptyMap()): String
	}

	object OkHttp : Http {
		private val client = OkHttpClient.Builder()
			.connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
		override fun get(url: String): String = client.newCall(Request.Builder().url(url).build()).execute().use {
			if (!it.isSuccessful) throw IOException("HTTP ${it.code} for $url")
			it.body?.string().orEmpty()
		}
		override fun post(url: String, body: String, contentType: String, headers: Map<String, String>): String {
			val b = Request.Builder().url(url).post(body.toRequestBody(contentType.toMediaType()))
			headers.forEach { (k, v) -> b.header(k, v) }
			return client.newCall(b.build()).execute().use {
				if (!it.isSuccessful) throw IOException("HTTP ${it.code} for $url")
				it.body?.string().orEmpty()
			}
		}
	}

	// ------------------------------------------------------------- SSDP

	const val SSDP_HOST = "239.255.255.250:1900"

	/** M-SEARCH for one search target, exactly as the desktop sends it. */
	fun mSearch(searchTarget: String): String =
		"M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_HOST\r\nMAN: \"ssdp:discover\"\r\nMX: 3\r\nST: $searchTarget\r\n\r\n"

	/** Search targets per kind: renderers, Sonos ZonePlayers, Roku ECP. */
	val SEARCH_TARGETS: Map<Kind, String> = mapOf(
		Kind.DLNA to "urn:schemas-upnp-org:device:MediaRenderer:1",
		Kind.SONOS to "urn:schemas-upnp-org:device:ZonePlayer:1",
		Kind.ROKU to "roku:ecp",
	)

	/** Headers of one SSDP reply (keys upper-cased), or empty if not a reply. */
	fun parseSsdpResponse(text: String): Map<String, String> {
		if (!text.startsWith("HTTP/1.1 200")) return emptyMap()
		val out = LinkedHashMap<String, String>()
		for (line in text.split("\r\n", "\n").drop(1)) {
			val i = line.indexOf(':')
			if (i > 0) out[line.substring(0, i).trim().uppercase()] = line.substring(i + 1).trim()
		}
		return out
	}

	/** SSDP LOCATIONs grouped by kind, from raw replies. Sonos ZonePlayers also
	 * answer the MediaRenderer search on some firmware: a LOCATION whose reply
	 * says ZonePlayer wins, so it is not listed twice. */
	fun locationsByKind(replies: List<Pair<Kind, Map<String, String>>>): Map<Kind, List<String>> {
		val out = LinkedHashMap<Kind, LinkedHashSet<String>>()
		for ((kind, headers) in replies) {
			val loc = headers["LOCATION"]?.takeIf { it.isNotEmpty() } ?: continue
			val st = headers["ST"].orEmpty()
			val real = when {
				st.contains("ZonePlayer") -> Kind.SONOS
				st == "roku:ecp" -> Kind.ROKU
				kind == Kind.ROKU -> continue // a non-Roku reply to the Roku search
				else -> kind
			}
			if (real != Kind.SONOS && out[Kind.SONOS]?.contains(loc) == true) continue
			if (real == Kind.SONOS) out[Kind.DLNA]?.remove(loc)
			out.getOrPut(real) { LinkedHashSet() }.add(loc)
		}
		return out.mapValues { it.value.toList() }
	}

	// --------------------------------------------- UPnP device description

	data class Description(val name: String, val manufacturer: String, val avTransportControlUrl: String, val isSonos: Boolean)

	private fun tag(xml: String, name: String): String =
		Regex("<$name[^>]*>([^<]*)</$name>").find(xml)?.groupValues?.get(1)?.trim().orEmpty()

	/** friendlyName + the AVTransport controlURL resolved against the
	 * description URL, from a device description document. Null without one. */
	fun parseDescription(location: String, xml: String): Description? {
		val services = Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { it.groupValues[1] }.toList()
		val av = services.firstOrNull { tag(it, "serviceType").contains("AVTransport") } ?: return null
		val control = tag(av, "controlURL")
		if (control.isEmpty()) return null
		val resolved = runCatching { URL(URL(location), control).toString() }.getOrDefault(control)
		val deviceType = tag(xml, "deviceType")
		val maker = tag(xml, "manufacturer")
		val sonos = deviceType.contains("ZonePlayer") || maker.contains("Sonos", ignoreCase = true)
		return Description(tag(xml, "friendlyName").ifEmpty { "Renderer" }, maker, resolved, sonos)
	}

	/** The well-known Sonos AVTransport endpoint for a speaker address. */
	fun sonosControlUrl(ip: String): String = "http://$ip:1400/MediaRenderer/AVTransport/Control"

	// ------------------------------------------------------- AVTransport

	fun xmlEscape(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

	/** DIDL-Lite for one item; Sonos is tagged a music track on purpose (the
	 * desktop's rule: a broadcast label makes Sonos withhold tone controls). */
	fun didl(url: String, title: String, mime: String, sonos: Boolean): String {
		val cls = if (sonos || mime.startsWith("audio/")) "object.item.audioItem.musicTrack" else "object.item.videoItem"
		val proto = mime.ifEmpty { "*" }
		return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
			"xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
			"<item id=\"\" parentID=\"0\" restricted=\"1\"><dc:title>${xmlEscape(title)}</dc:title>" +
			"<upnp:class>$cls</upnp:class>" +
			"<res protocolInfo=\"http-get:*:$proto:DLNA.ORG_OP=01;DLNA.ORG_CI=0\">${xmlEscape(url)}</res></item></DIDL-Lite>"
	}

	fun soapEnvelope(inner: String): String =
		"<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
		"<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
		"<s:Body>$inner</s:Body></s:Envelope>"

	fun soapAction(action: String): String = "\"urn:schemas-upnp-org:service:AVTransport:1#$action\""

	fun setUriBody(url: String, title: String, mime: String, sonos: Boolean): String = soapEnvelope(
		"<u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
		"<InstanceID>0</InstanceID><CurrentURI>${xmlEscape(url)}</CurrentURI>" +
		"<CurrentURIMetaData>${xmlEscape(didl(url, title, mime, sonos))}</CurrentURIMetaData></u:SetAVTransportURI>")

	fun transportBody(action: String): String = soapEnvelope(
		if (action == "Play")
			"<u:Play xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play>"
		else "<u:$action xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID></u:$action>")

	private fun soap(http: Http, controlUrl: String, action: String, body: String) {
		http.post(controlUrl, body, "text/xml; charset=\"utf-8\"", mapOf("SOAPACTION" to soapAction(action)))
	}

	// ------------------------------------------------------------- Roku ECP

	const val ROKU_MEDIA_PLAYER = "2213"
	private val ROKU_VIDEO = mapOf("video/mp4" to "mp4", "application/vnd.apple.mpegurl" to "hls")
	private val ROKU_AUDIO = mapOf("audio/mpeg" to "mp3", "audio/aac" to "aac", "audio/flac" to "flac", "audio/wav" to "wav")

	/** Roku plays HLS/MP4 (video) and common audio only: no MPEG-TS. */
	fun rokuSupports(mime: String): Boolean = mime in ROKU_VIDEO || mime in ROKU_AUDIO

	fun rokuLaunchUrl(base: String, url: String, title: String, mime: String): String {
		val audio = mime.startsWith("audio/")
		val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8") }
		val params = if (audio) "t=a&u=${enc(url)}&audioName=${enc(title)}&audioFormat=${ROKU_AUDIO[mime] ?: "mp3"}"
			else "t=v&u=${enc(url)}&videoName=${enc(title)}&videoFormat=${ROKU_VIDEO[mime] ?: "hls"}"
		return "${base.trimEnd('/')}/launch/$ROKU_MEDIA_PLAYER?$params"
	}

	fun rokuName(deviceInfoXml: String): String {
		for (t in listOf("friendly-device-name", "user-device-name", "default-device-name", "model-name")) {
			val v = tag(deviceInfoXml, t)
			if (v.isNotEmpty()) return v
		}
		return "Roku"
	}

	/** ECP lives at the server root; the SSDP LOCATION is the description. */
	fun rokuBase(location: String): String {
		val u = URL(location)
		return "${u.protocol}://${u.authority}"
	}

	// ------------------------------------------------------------ Kodi RPC

	fun kodiPayload(method: String, params: JSONObject = JSONObject()): String =
		JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).put("params", params).toString()

	/** Player ids from a GetActivePlayers reply; an "error" member is a refusal. */
	fun kodiPlayerIds(reply: String): List<Int> {
		val root = JSONObject(reply)
		if (root.has("error")) throw IOException("Kodi refused: ${root.getJSONObject("error").optString("message")}")
		val result = root.optJSONArray("result") ?: return emptyList()
		return (0 until result.length()).map { result.getJSONObject(it).optInt("playerid", 1) }
	}

	fun kodiOpenPayload(url: String): String =
		kodiPayload("Player.Open", JSONObject().put("item", JSONObject().put("file", url)))

	/** Kodi's web server base from an mDNS host + port. */
	fun kodiBase(host: String, port: Int): String = "http://${host.trimEnd('.')}:$port"

	// ------------------------------------------------------------- control

	/** MIME from the stream URL's shape, as the desktop's probe reports it. */
	fun mimeFor(url: String): String {
		val clean = url.substringBefore('?').substringBefore('|').lowercase()
		return when {
			clean.endsWith(".m3u8") -> "application/vnd.apple.mpegurl"
			clean.endsWith(".mp4") -> "video/mp4"
			clean.endsWith(".mp3") -> "audio/mpeg"
			clean.endsWith(".aac") -> "audio/aac"
			else -> "video/mp2t"
		}
	}

	/** Tell a device to play [url]. Roku refuses MPEG-TS honestly. */
	fun play(http: Http, device: Device, url: String, title: String) {
		val mime = mimeFor(url)
		when (device.kind) {
			Kind.DLNA, Kind.SONOS -> {
				soap(http, device.target, "SetAVTransportURI", setUriBody(url, title, mime, device.kind == Kind.SONOS))
				soap(http, device.target, "Play", transportBody("Play"))
			}
			Kind.ROKU -> {
				if (!rokuSupports(mime)) throw IOException("roku_ts")
				http.post(rokuLaunchUrl(device.target, url, title, mime), "", "text/plain")
			}
			Kind.KODI -> {
				val reply = http.post("${device.target.trimEnd('/')}/jsonrpc", kodiOpenPayload(url), "application/json")
				JSONObject(reply).let { if (it.has("error")) throw IOException("Kodi refused: ${it.getJSONObject("error").optString("message")}") }
			}
		}
	}

	fun pause(http: Http, device: Device) {
		when (device.kind) {
			Kind.DLNA, Kind.SONOS -> soap(http, device.target, "Pause", transportBody("Pause"))
			Kind.ROKU -> http.post("${device.target.trimEnd('/')}/keypress/Play", "", "text/plain")
			Kind.KODI -> for (id in activeKodi(http, device)) rpc(http, device, "Player.PlayPause", JSONObject().put("playerid", id))
		}
	}

	fun resume(http: Http, device: Device) {
		when (device.kind) {
			Kind.DLNA, Kind.SONOS -> soap(http, device.target, "Play", transportBody("Play"))
			Kind.ROKU -> http.post("${device.target.trimEnd('/')}/keypress/Play", "", "text/plain")
			Kind.KODI -> for (id in activeKodi(http, device)) rpc(http, device, "Player.PlayPause", JSONObject().put("playerid", id))
		}
	}

	fun stop(http: Http, device: Device) {
		when (device.kind) {
			Kind.DLNA, Kind.SONOS -> runCatching { soap(http, device.target, "Stop", transportBody("Stop")) }
			Kind.ROKU -> runCatching { http.post("${device.target.trimEnd('/')}/keypress/Home", "", "text/plain") } // ECP has no stop; Home leaves the player.
			Kind.KODI -> runCatching { for (id in activeKodi(http, device)) rpc(http, device, "Player.Stop", JSONObject().put("playerid", id)) }
		}
	}

	private fun rpc(http: Http, device: Device, method: String, params: JSONObject): String =
		http.post("${device.target.trimEnd('/')}/jsonrpc", kodiPayload(method, params), "application/json")

	private fun activeKodi(http: Http, device: Device): List<Int> = kodiPlayerIds(rpc(http, device, "Player.GetActivePlayers", JSONObject()))

	// ----------------------------------------------------------- discovery

	/** SSDP sweep for all three SSDP kinds at once (one multicast lock, the
	 * desktop's repeated-search rule), then description fetches off-socket. */
	suspend fun discover(context: Context, http: Http = OkHttp, timeoutMs: Long = 3500): List<Device> = withContext(Dispatchers.IO) {
		val replies = ArrayList<Pair<Kind, Map<String, String>>>()
		val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
		val lock = wifi?.createMulticastLock("aiptv-cast")?.apply { setReferenceCounted(false); acquire() }
		try {
			val socket = MulticastSocket(null as java.net.SocketAddress?)
			socket.reuseAddress = true
			socket.bind(java.net.InetSocketAddress(0))
			socket.timeToLive = 2
			val group = InetAddress.getByName("239.255.255.250")
			val deadline = System.currentTimeMillis() + timeoutMs
			var searches = 0
			var nextSearch = 0L
			while (System.currentTimeMillis() < deadline) {
				val now = System.currentTimeMillis()
				if (now >= nextSearch && searches < 3) {
					for ((_, st) in SEARCH_TARGETS) {
						val bytes = mSearch(st).toByteArray(Charsets.UTF_8)
						runCatching { socket.send(DatagramPacket(bytes, bytes.size, group, 1900)) }
					}
					searches++
					nextSearch = now + timeoutMs / 4
				}
				socket.soTimeout = 300
				try {
					val buf = ByteArray(65536)
					val packet = DatagramPacket(buf, buf.size)
					socket.receive(packet)
					val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
					val headers = parseSsdpResponse(text)
					val st = headers["ST"].orEmpty()
					val kind = SEARCH_TARGETS.entries.firstOrNull { st == it.value }?.key ?: continue
					replies += kind to headers
				} catch (_: java.net.SocketTimeoutException) { }
			}
			socket.close()
		} catch (_: Exception) { } finally { runCatching { lock?.release() } }

		val byKind = locationsByKind(replies)
		val devices = ArrayList<Device>()
		for (loc in byKind[Kind.DLNA].orEmpty() + byKind[Kind.SONOS].orEmpty()) {
			val desc = runCatching { parseDescription(loc, http.get(loc)) }.getOrNull() ?: continue
			devices += if (desc.isSonos) Device(Kind.SONOS, desc.name, desc.avTransportControlUrl)
				else Device(Kind.DLNA, desc.name, desc.avTransportControlUrl)
		}
		for (loc in byKind[Kind.ROKU].orEmpty()) {
			val base = runCatching { rokuBase(loc) }.getOrNull() ?: continue
			val name = runCatching { rokuName(http.get("$base/query/device-info")) }.getOrDefault("Roku")
			devices += Device(Kind.ROKU, name, base)
		}
		devices += discoverKodi(context)
		devices.distinctBy { it.kind to it.target }.sortedBy { it.name.lowercase() }
	}

	/** Kodi over mDNS: Android NSD resolves _xbmc-jsonrpc-h services. */
	private suspend fun discoverKodi(context: Context): List<Device> = withContext(Dispatchers.IO) {
		val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return@withContext emptyList()
		val found = java.util.Collections.synchronizedList(ArrayList<Device>())
		val latch = CountDownLatch(1)
		val listener = object : NsdManager.DiscoveryListener {
			override fun onServiceFound(service: NsdServiceInfo) {
				nsd.resolveService(service, object : NsdManager.ResolveListener {
					override fun onServiceResolved(resolved: NsdServiceInfo) {
						val host = resolved.host?.hostAddress ?: return
						found += Device(Kind.KODI, resolved.serviceName, kodiBase(host, resolved.port))
					}
					override fun onResolveFailed(s: NsdServiceInfo, e: Int) {}
				})
			}
			override fun onDiscoveryStarted(t: String) {}
			override fun onDiscoveryStopped(t: String) {}
			override fun onServiceLost(s: NsdServiceInfo) {}
			override fun onStartDiscoveryFailed(t: String, e: Int) { latch.countDown() }
			override fun onStopDiscoveryFailed(t: String, e: Int) {}
		}
		runCatching { nsd.discoverServices("_xbmc-jsonrpc-h._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }
		latch.await(2500, TimeUnit.MILLISECONDS)
		runCatching { nsd.stopServiceDiscovery(listener) }
		Thread.sleep(300) // resolves already in flight land just after the window
		ArrayList(found)
	}
}
