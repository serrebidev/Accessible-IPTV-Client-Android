package dev.serrebi.accessibleiptv

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Settings, sources, favourites and remembered audio tracks, kept as plain JSON in prefs. */
class Prefs(context: Context) {
	companion object {
		const val DEFAULT_BUFFER = 25f
		const val DEFAULT_MAX_BUFFER = 30f
	}

	private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

	var sources: List<Source>
		get() = JSONArray(sp.getString("sources", "[]")).let { a -> List(a.length()) { Source.fromJson(a.getJSONObject(it)) } }
		set(v) = sp.edit { putString("sources", JSONArray(v.map { it.toJson() }).toString()) }

	var favorites: Set<String>
		get() = sp.getStringSet("favorites", emptySet())!!.toSet()
		set(v) = sp.edit { putStringSet("favorites", v) }

	@Synchronized fun toggleFavorite(key: String): Boolean {
		val now = key !in favorites
		favorites = if (now) favorites + key else favorites - key
		return now
	}

	/** Saves a source; one place, so a background fetch cannot lose an edit made meanwhile. */
	@Synchronized fun upsertSource(src: Source) { sources = sources.filter { it.id != src.id } + src }

	@Synchronized fun removeSource(id: String) { sources = sources.filter { it.id != id } }

	@Synchronized fun setSourceEpgUrl(id: String, url: String) { sources = sources.map { if (it.id == id) it.copy(epgUrl = url) else it } }

	/**
	 * Moves what is saved per channel after the channel ids changed. [moved] maps channel
	 * keys, [movedGuide] maps [GuideAssign.key]s (favourite lists and guide assignments).
	 */
	@Synchronized fun remapChannelKeys(moved: Map<String, String>, movedGuide: Map<String, String> = emptyMap()) {
		if (movedGuide.isNotEmpty()) {
			favouriteLists = favouriteLists.map { l -> l.copy(entries = l.entries.map { e -> movedGuide[e.key]?.let { e.copy(key = it) } ?: e }) }
			epgOverrides = epgOverrides.mapKeys { movedGuide[it.key] ?: it.key }
		}
		if (moved.isEmpty()) return
		savedSearches = savedSearches.map { s -> s.copy(channelKeys = s.channelKeys.mapTo(HashSet()) { moved[it] ?: it }) }
		resume = resume.map { (k, p) -> (moved[k] ?: k) to p }
		favorites = favorites.mapTo(HashSet()) { moved[it] ?: it }
		recent = recent.map { moved[it] ?: it }
		val t = tracks
		if (t.length() > 0) {
			val out = JSONObject()
			for (k in t.keys()) out.put(moved[k] ?: k, t.getString(k))
			sp.edit { putString("channelTracks", out.toString()) }
		}
	}

	/** Drops a deleted playlist's favourites, remembered tracks and recent keys. */
	@Synchronized fun dropChannelKeys(prefix: String) {
		favorites = favorites.filterNot { it.startsWith(prefix) }.toSet()
		recent = recent.filterNot { it.startsWith(prefix) }
		val t = tracks
		if (t.length() > 0) {
			val out = JSONObject()
			for (k in t.keys()) if (!k.startsWith(prefix)) out.put(k, t.getString(k))
			sp.edit { putString("channelTracks", out.toString()) }
		}
	}

	var preferAudioDescription: Boolean
		get() = sp.getBoolean("preferAd", true)
		set(v) = sp.edit { putBoolean("preferAd", v) }

	/** Comma-separated track names or languages, most wanted first. */
	var audioKeywords: String
		get() = sp.getString("audioKeywords", "")!!
		set(v) = sp.edit { putString("audioKeywords", v) }

	var useExternalPlayer: Boolean
		get() = sp.getBoolean("externalPlayer", false)
		set(v) = sp.edit { putBoolean("externalPlayer", v) }

	/** Desktop's "Show Stream URL": adds the URL to channel details. */
	var showStreamUrl: Boolean
		get() = sp.getBoolean("showStreamUrl", false)
		set(v) = sp.edit { putBoolean("showStreamUrl", v) }

	/** Live cushion built during playback; first start needs only half a second. */
	// Historical defaults migrate; other explicit settings are kept for every provider.
	var bufferSeconds: Double
		get() = sp.getFloat("bufferSeconds", DEFAULT_BUFFER).toDouble().let { if (it == 6.0 || it == 10.0) DEFAULT_BUFFER.toDouble() else it }
		set(v) = sp.edit { putFloat("bufferSeconds", v.toFloat()) }

	/** Desktop internal_player_max_buffer_seconds: ceiling for the +1 s per stall. */
	var maxBufferSeconds: Double
		get() = sp.getFloat("maxBufferSeconds", DEFAULT_MAX_BUFFER).toDouble()
			.let { if (it == 18.0) DEFAULT_MAX_BUFFER.toDouble() else it }.coerceAtLeast(bufferSeconds)
		set(v) = sp.edit { putFloat("maxBufferSeconds", v.toFloat()) }

	var epgDaysAhead: Int
		get() = sp.getInt("epgDaysAhead", 2)
		set(v) = sp.edit { putInt("epgDaysAhead", v) }

	/** Which channel set the guide was built for; see [App.guideStale]. */
	var guideFingerprint: Int
		get() = sp.getInt("guideFingerprint", 0)
		set(v) = sp.edit { putInt("guideFingerprint", v) }

	var lastUpdateCheck: Long
		get() = sp.getLong("lastUpdateCheck", 0)
		set(v) = sp.edit { putLong("lastUpdateCheck", v) }

	var lastEpgImport: Long
		get() = sp.getLong("lastEpgImport", 0)
		set(v) = sp.edit { putLong("lastEpgImport", v) }

	/** Manual guide assignments: [GuideAssign.key] -> guide channel id. Desktop key: epg_channel_overrides. */
	var epgOverrides: Map<String, String>
		get() = runCatching {
			val o = JSONObject(sp.getString("epgChannelOverrides", "{}")!!)
			o.keys().asSequence().associateWith { o.getString(it) }
				.filter { (k, v) -> k.length == 64 && v.isNotEmpty() && v.length <= 1024 }
		}.getOrDefault(emptyMap())
		set(v) = sp.edit { putString("epgChannelOverrides", JSONObject(v as Map<*, *>).toString()) }

	/** Assigns [guideId] to [ch]; a blank guide id removes the assignment (automatic matching). */
	@Synchronized fun setEpgOverride(ch: Channel, guideId: String) {
		val k = GuideAssign.key(ch)
		if (k.isEmpty()) return
		epgOverrides = if (guideId.isBlank()) epgOverrides - k else epgOverrides + (k to guideId.trim())
	}

	/** Recording connection limit per source (account): source id -> 0 (no limit) to 64. */
	var recordingLimits: Map<String, Int>
		get() = runCatching {
			val o = JSONObject(sp.getString("recordingLimits", "{}")!!)
			o.keys().asSequence().associateWith { o.getInt(it) }.filterValues { RecordingLimits.valid(it) }
		}.getOrDefault(emptyMap())
		set(v) = sp.edit { putString("recordingLimits", JSONObject(v as Map<*, *>).toString()) }

	/** The recording connection limit for one source; 0 (no limit) when unset. */
	fun recordingLimit(sourceId: String) = recordingLimits[sourceId] ?: 0

	@Synchronized fun setRecordingLimit(sourceId: String, limit: Int) {
		require(RecordingLimits.valid(limit)) { "Recording limit out of range" }
		recordingLimits = if (limit == 0) recordingLimits - sourceId else recordingLimits + (sourceId to limit)
	}

	/** Saved programme searches (desktop key: saved programme searches); see [SavedSearches]. */
	var savedSearches: List<SavedSearches.Search>
		get() = SavedSearches.parse(sp.getString("savedSearches", "[]")!!)
		set(v) = sp.edit { putString("savedSearches", SavedSearches.toJson(v)) }

	/** Identities of programmes a saved search has already announced, with their end times. */
	var savedSearchSeen: Map<String, Long>
		get() = SavedSearches.parseSeen(sp.getString("savedSearchSeen", "{}")!!)
		set(v) = sp.edit { putString("savedSearchSeen", SavedSearches.seenToJson(v)) }

	/** Named favourite lists, separate from the plain favourites; see [FavouriteLists]. */
	var favouriteLists: List<FavouriteLists.FavList>
		get() = FavouriteLists.parse(sp.getString("favouriteLists", "[]")!!)
		set(v) = sp.edit { putString("favouriteLists", FavouriteLists.toJson(v)) }

	/** Recording display titles by media URI string; the files themselves are never renamed. */
	var recordingTitles: Map<String, String>
		get() = runCatching {
			val o = JSONObject(sp.getString("recordingTitles", "{}")!!)
			o.keys().asSequence().associateWith { o.getString(it) }
		}.getOrDefault(emptyMap())
		set(v) = sp.edit { putString("recordingTitles", JSONObject(v as Map<*, *>).toString()) }

	/** Media URI strings of recordings moved to the recording trash. */
	var recordingTrash: Set<String>
		get() = sp.getStringSet("recordingTrash", emptySet())!!.toSet()
		set(v) = sp.edit { putStringSet("recordingTrash", v) }

	/** The saved recording playback queue, in play order; see [PlaybackQueue]. */
	var playbackQueue: List<PlaybackQueue.Entry>
		get() = PlaybackQueue.parse(sp.getString("playbackQueue", "[]")!!)
		set(v) = sp.edit { putString("playbackQueue", PlaybackQueue.toJson(v)) }

	/** Named saved playback queues, up to [PlaybackQueue.MAX_SAVED]; see [PlaybackQueue]. */
	var savedPlaybackQueues: List<PlaybackQueue.SavedQueue>
		get() = PlaybackQueue.parseSaved(sp.getString("savedPlaybackQueues", "{}")!!)
		set(v) = sp.edit { putString("savedPlaybackQueues", PlaybackQueue.toJsonSaved(v)) }

	/** When the last automatic playlist refresh finished; see [PlaylistRefresh]. */
	var lastPlaylistRefresh: Long
		get() = sp.getLong("lastPlaylistRefresh", 0)
		set(v) = sp.edit { putLong("lastPlaylistRefresh", v) }

	var lastGroup: String
		get() = sp.getString("lastGroup", "")!!
		set(v) = sp.edit { putString("lastGroup", v) }

	/** Minutes a scheduled recording starts early and runs late (desktop: 0 and 2). */
	var prePadMinutes: Int
		get() = sp.getInt("prePad", 0)
		set(v) = sp.edit { putInt("prePad", v) }

	var postPadMinutes: Int
		get() = sp.getInt("postPad", 2)
		set(v) = sp.edit { putInt("postPad", v) }

	/** Desktop "Automatic Announcements": 0 none, 1 errors only, 2 important events, 3 detailed status. */
	var announceLevel: Int
		get() = sp.getInt("announceLevel", 2)
		set(v) = sp.edit { putInt("announceLevel", v) }

	/** Subtitle text is spoken as it appears (a polite live region), like the desktop's subtitle speech. */
	var speakSubtitles: Boolean
		get() = sp.getBoolean("speakSubtitles", true)
		set(v) = sp.edit { putBoolean("speakSubtitles", v) }

	/** Desktop Player > Automatically Play the Next Episode; off by default, as there. */
	var autoNextEpisode: Boolean
		get() = sp.getBoolean("autoNextEpisode", false)
		set(v) = sp.edit { putBoolean("autoNextEpisode", v) }
	/** Player mute: kept across channels and restarts, applied to every new player. */
	var muted: Boolean
		get() = sp.getBoolean("muted", false)
		set(v) = sp.edit { putBoolean("muted", v) }

	/** Live channels played, newest first; [0] is the one on now, [1] the previous channel. */
	var recent: List<String>
		get() = JSONArray(sp.getString("recent", "[]")).let { a -> List(a.length()) { a.getString(it) } }
		set(v) = sp.edit { putString("recent", JSONArray(v).toString()) }

	fun addRecent(key: String) {
		recent = (listOf(key) + recent.filter { it != key }).take(20)
	}

	/** Every setting, source and favourite as JSON, for Export settings. Typed so Import restores ints as ints. */
	fun export(): JSONObject {
		val out = JSONObject()
		for ((k, v) in sp.all) out.put(k, when (v) {
			is String -> JSONObject().put("s", v)
			is Boolean -> JSONObject().put("b", v)
			is Int -> JSONObject().put("i", v)
			is Long -> JSONObject().put("l", v)
			is Float -> JSONObject().put("f", v.toDouble())
			is Set<*> -> JSONObject().put("set", JSONArray(v.toList()))
			else -> continue
		})
		return JSONObject().put("app", "AccessibleIPTV-Android").put("settings", out)
	}

	/** Replaces every setting with an [export]. Throws on a file that is not one. */
	fun import(o: JSONObject) {
		require(o.optString("app") == "AccessibleIPTV-Android") { "Not a settings file" }
		val all = o.getJSONObject("settings")
		// Validate before committing: wrong types or broken JSON can otherwise prevent every future launch.
		for (k in all.keys()) {
			val v = all.getJSONObject(k)
			val type = when (k) {
				"sources", "recent", "channelTracks", "audioKeywords", "lastGroup", "resumePositions", "epgChannelOverrides", "recordingLimits", "savedSearches", "savedSearchSeen", "favouriteLists", "recordingTitles", "playbackQueue", "savedPlaybackQueues" -> "s"
				"preferAd", "externalPlayer", "showStreamUrl", "speakSubtitles", "autoNextEpisode", "muted" -> "b"
				"bufferSeconds", "maxBufferSeconds" -> "f"
				"epgDaysAhead", "guideFingerprint", "prePad", "postPad", "announceLevel" -> "i"
				"lastUpdateCheck", "lastEpgImport", "lastPlaylistRefresh" -> "l"
				"favorites", "recordingTrash" -> "set"
				else -> v.keys().asSequence().singleOrNull()
			}
			require(v.length() == 1 && type in setOf("s", "b", "f", "i", "l", "set") && v.has(type!!)) { "Invalid setting: $k" }
			when (k) {
				"sources" -> JSONArray(v.getString("s")).let { a -> repeat(a.length()) { Source.fromJson(a.getJSONObject(it)) } }
				"recent" -> JSONArray(v.getString("s")).let { a -> repeat(a.length()) { a.getString(it) } }
				"channelTracks" -> JSONObject(v.getString("s"))
				"epgChannelOverrides" -> JSONObject(v.getString("s"))
				"recordingLimits" -> JSONObject(v.getString("s")).let { o -> o.keys().forEach { require(RecordingLimits.valid(o.getInt(it))) { "Invalid recording limit" } } }
				"savedSearches" -> SavedSearches.parse(v.getString("s"))
				"savedSearchSeen" -> SavedSearches.parseSeen(v.getString("s"))
				"favouriteLists" -> FavouriteLists.parse(v.getString("s"))
				"recordingTitles" -> JSONObject(v.getString("s"))
				"playbackQueue" -> PlaybackQueue.parse(v.getString("s"))
				"savedPlaybackQueues" -> PlaybackQueue.parseSaved(v.getString("s"))
				"bufferSeconds", "maxBufferSeconds" -> require(v.getDouble("f").isFinite() && v.getDouble("f") > 0 && v.getDouble("f") <= 300) { "Invalid buffer" }
				"epgDaysAhead" -> require(v.getInt("i") in 1..14) { "Invalid guide window" }
				"prePad", "postPad" -> require(v.getInt("i") in 0..180) { "Invalid recording padding" }
				"announceLevel" -> require(v.getInt("i") in 0..3) { "Invalid announcement level" }
			}
		}
		sp.edit {
			clear()
			for (k in all.keys()) {
				val v = all.getJSONObject(k)
				when {
					v.has("s") -> putString(k, v.getString("s"))
					v.has("b") -> putBoolean(k, v.getBoolean("b"))
					v.has("i") -> putInt(k, v.getInt("i"))
					v.has("l") -> putLong(k, v.getLong("l"))
					v.has("f") -> putFloat(k, v.getDouble("f").toFloat())
					v.has("set") -> v.getJSONArray("set").let { a -> putStringSet(k, (0 until a.length()).mapTo(HashSet()) { a.getString(it) }) }
				}
			}
		}
	}

	/** Where a film, episode or catch-up was left; newest first, capped at 50. */
	var resume: List<Pair<String, Long>>
		get() {
			val o = JSONObject(sp.getString("resumePositions", "{}")!!)
			return o.keys().asSequence().mapNotNull { k ->
				val e = o.optJSONObject(k) ?: return@mapNotNull null
				val p = e.optLong("p"); val t = e.optLong("t")
				if (p > 0) k to p else null
			}.sortedByDescending { o.optJSONObject(it.first)?.optLong("t") ?: 0L }.toList()
		}
		set(v) {
			val o = JSONObject(); val now = System.currentTimeMillis()
			v.take(50).forEachIndexed { i, (k, p) -> o.put(k, JSONObject().put("p", p).put("t", now - i)) }
			sp.edit { putString("resumePositions", o.toString()) }
		}

	/** Newest resume entries with their saved order kept; [save] writes one or clears it at the end. */
	fun rememberResume(key: String, positionMs: Long) {
		if (key.isEmpty() || positionMs < 5_000) return
		val rest = resume.filterNot { it.first == key }
		resume = listOf(key to positionMs) + rest
	}

	fun clearResume(key: String) { resume = resume.filterNot { it.first == key } }

	private val tracks get() = JSONObject(sp.getString("channelTracks", "{}")!!)

	/** Track name picked by hand on a channel; comes back ahead of every other rule. */
	fun rememberedTrack(channelKey: String): String? = tracks.optString(channelKey).ifEmpty { null }

	fun rememberTrack(channelKey: String, name: String) =
		sp.edit { putString("channelTracks", tracks.put(channelKey, name).toString()) }
}
