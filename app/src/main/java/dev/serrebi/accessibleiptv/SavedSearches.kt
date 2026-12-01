package dev.serrebi.accessibleiptv

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * Saved programme searches (desktop: View > Saved Programme Searches). Up to [MAX] title or
 * description searches; each is scoped to all channels, one channel, or a snapshot of a named
 * favourite list's channel keys. Searches run after guide imports over the next 14 days; a
 * programme is announced once, tracked by a seen identity like the desktop's.
 */
object SavedSearches {
	const val MAX = 30
	const val MAX_RESULTS = 500
	const val WINDOW_MS = 14L * 86_400_000L

	data class Search(val id: String, val query: String, val description: Boolean, val channelKeys: Set<String>) {
		fun toJson(): JSONObject = JSONObject().put("id", id).put("q", query).put("d", description)
			.put("ch", JSONArray(channelKeys.toList()))

		companion object {
			fun fromJson(o: JSONObject): Search? {
				val id = o.optString("id"); val q = o.optString("q").trim()
				if (id.isEmpty() || q.length !in 2..100) return null
				val a = o.optJSONArray("ch") ?: JSONArray()
				return Search(id, q, o.optBoolean("d"), (0 until a.length()).mapTo(HashSet()) { a.optString(it) }.filter { it.isNotEmpty() }.toSet())
			}
		}
	}

	/** Keeps valid rows only, de-duplicated by id, capped at [MAX] (desktop normalize). */
	fun normalize(list: List<Search>): List<Search> {
		val seen = HashSet<String>()
		return list.filter { it.query.trim().length in 2..100 && seen.add(it.id) }.take(MAX)
	}

	fun parse(json: String): List<Search> = runCatching {
		val a = JSONArray(json)
		normalize((0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> Search.fromJson(o) } })
	}.getOrDefault(emptyList())

	fun toJson(list: List<Search>): String = JSONArray(normalize(list).map { it.toJson() }).toString()

	/** A new search, or null when the query is not 2 to 100 characters. */
	fun newSearch(query: String, description: Boolean, channelKeys: Set<String> = emptySet()): Search? {
		val q = query.trim()
		if (q.length !in 2..100) return null
		return Search(UUID.randomUUID().toString().replace("-", ""), q, description, channelKeys)
	}

	/** One programme seen under one search; the same slot is never announced twice. */
	fun identity(s: Search, p: Programme): String {
		val raw = "${s.id}|${p.channelKey}|${p.start}"
		return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
	}

	data class Outcome(val matches: List<Programme>, val truncated: Boolean)

	/** Programmes in the next 14 days whose title (and description, when asked) holds the query. */
	fun match(s: Search, programmes: List<Programme>, now: Long = System.currentTimeMillis()): Outcome {
		val q = s.query.lowercase()
		val scoped = programmes.filter { p ->
			p.start >= now && p.start <= now + WINDOW_MS && p.stop > p.start &&
				(s.channelKeys.isEmpty() || p.channelKey in s.channelKeys) &&
				(p.title.lowercase().contains(q) || (s.description && p.description.lowercase().contains(q)))
		}.sortedWith(compareBy({ it.start }, { it.channelKey }, { it.title }))
		val dedup = scoped.distinctBy { identity(s, it) }
		return Outcome(dedup.take(MAX_RESULTS), dedup.size > MAX_RESULTS)
	}

	/** Seen identities kept only while their programme has not ended (plus a day's slack). */
	fun normalizeSeen(seen: Map<String, Long>, now: Long = System.currentTimeMillis()): Map<String, Long> =
		seen.filter { (_, end) -> end > now && end <= now + WINDOW_MS + 86_400_000L }
			.entries.sortedBy { it.value }.takeLast(20_000).associate { it.key to it.value }

	fun parseSeen(json: String): Map<String, Long> = runCatching {
		val o = JSONObject(json)
		o.keys().asSequence().associateWith { o.getLong(it) }
	}.getOrDefault(emptyMap())

	fun seenToJson(seen: Map<String, Long>): String = JSONObject(seen as Map<*, *>).toString()

	private const val NOTIF_CHANNEL = "saved-searches"

	/**
	 * Runs every saved search against the freshly imported guide and notifies about programmes
	 * not seen before. Returns the number of new matches. Called after a guide import.
	 */
	fun runAfterImport(c: Context, programmes: List<Programme>, now: Long = System.currentTimeMillis()): Int {
		val prefs = Prefs(c)
		val searches = prefs.savedSearches
		if (searches.isEmpty()) return 0
		var seen = normalizeSeen(prefs.savedSearchSeen, now)
		var fresh = 0
		for (s in searches) {
			for (p in match(s, programmes, now).matches) {
				val id = identity(s, p)
				if (id !in seen) fresh++
				seen = seen + (id to p.stop)
			}
		}
		prefs.savedSearchSeen = normalizeSeen(seen, now)
		if (fresh > 0) notify(c, fresh)
		return fresh
	}

	private fun notify(c: Context, count: Int) {
		val nm = c.getSystemService(NotificationManager::class.java)
		nm.createNotificationChannel(NotificationChannel(NOTIF_CHANNEL, c.getString(R.string.saved_searches), NotificationManager.IMPORTANCE_DEFAULT))
		val open = PendingIntent.getActivity(c, 0, Intent(c, SavedSearchesActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
		nm.notify(9201, NotificationCompat.Builder(c, NOTIF_CHANNEL)
			.setSmallIcon(android.R.drawable.ic_dialog_info)
			.setContentTitle(c.getString(R.string.saved_searches))
			.setContentText(c.getString(R.string.new_matches, count))
			.setContentIntent(open).setAutoCancel(true).build())
	}
}
