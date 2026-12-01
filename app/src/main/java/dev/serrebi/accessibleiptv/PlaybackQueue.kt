package dev.serrebi.accessibleiptv

/**
 * The recording playback queue (desktop: Recording Playback Queue). An ordered list of saved
 * recordings played one after another from the beginning. A manual stop in the player cancels
 * automatic advancement; Stop after Current Recording lets the current file finish.
 */
object PlaybackQueue {
	data class Entry(val id: String, val name: String) {
		fun toJson() = org.json.JSONObject().put("id", id).put("name", name)
		companion object {
			fun fromJson(o: org.json.JSONObject): Entry? {
				val id = o.optString("id")
				return if (id.isEmpty()) null else Entry(id, o.optString("name"))
			}
		}
	}

	const val MAX_ENTRIES = 500

	fun parse(json: String): List<Entry> = runCatching {
		val a = org.json.JSONArray(json)
		(0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> Entry.fromJson(o) } }.take(MAX_ENTRIES)
	}.getOrDefault(emptyList())

	fun toJson(entries: List<Entry>): String = org.json.JSONArray(entries.map { it.toJson() }).toString()

	/** Adds recordings not already queued (desktop queue add). */
	fun add(entries: List<Entry>, more: List<Entry>): List<Entry> {
		val known = entries.mapTo(HashSet()) { it.id }
		return (entries + more.filter { known.add(it.id) }).take(MAX_ENTRIES)
	}

	/** Removes one entry, or moves it one step; returns the new index of the entry. */
	fun edit(entries: List<Entry>, index: Int, delta: Int?): List<Entry> {
		if (index !in entries.indices) return entries
		if (delta == null) return entries.filterIndexed { i, _ -> i != index }
		if (delta != -1 && delta != 1) return entries
		val j = index + delta
		if (j !in entries.indices) return entries
		return entries.toMutableList().also { it[index] = entries[j]; it[j] = entries[index] }
	}

	@Volatile var playing = false
	@Volatile var stopAfterCurrent = false

	/** Set just before the queue itself opens the next player screen, so that screen does not read as a manual play. */
	@Volatile var expectingNext = false

	/** Starts the queue: plays the first entry; the player advances as each one ends. */
	fun start(c: android.content.Context, prefs: Prefs) {
		val q = prefs.playbackQueue
		if (q.isEmpty()) { playing = false; return }
		playing = true
		stopAfterCurrent = false
		expectingNext = true
		Player.play(c, q.first().id, q.first().name, "", catchup = true)
	}

	/** Called by the player when a queued recording ends: plays the next, or stops the queue. */
	fun advance(c: android.content.Context, prefs: Prefs): Boolean {
		if (!playing) return false
		if (stopAfterCurrent) { stop(); return true }
		val q = prefs.playbackQueue
		if (q.isEmpty()) { stop(); return true }
		prefs.playbackQueue = q.drop(1)
		val next = prefs.playbackQueue.firstOrNull()
		if (next == null) { stop(); return true }
		expectingNext = true
		Player.play(c, next.id, next.name, "", catchup = true)
		return true
	}

	fun stop() { playing = false; stopAfterCurrent = false }
}
