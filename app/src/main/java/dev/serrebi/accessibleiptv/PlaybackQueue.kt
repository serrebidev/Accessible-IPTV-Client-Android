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
	const val MAX_SAVED = 30

	/** A named saved queue (desktop saved_recording_queues). Stored, like the desktop, as a
	 * JSON object mapping each name to its entries in play order; the same shape on iOS. */
	data class SavedQueue(val name: String, val entries: List<Entry>)

	/** A queue name of 1 to 80 characters, trimmed, no control characters (desktop saved_queues). */
	fun cleanSavedName(value: String): String? {
		val t = value.trim()
		return if (t.length in 1..80 && t.none { it.code < 32 || it.code == 127 }) t else null
	}

	/** Keeps valid saved queues only: bad names, case-duplicates and empty queues are dropped. */
	fun normalizeSaved(list: List<SavedQueue>): List<SavedQueue> {
		val names = HashSet<String>()
		return list.mapNotNull { q ->
			val name = cleanSavedName(q.name) ?: return@mapNotNull null
			if (!names.add(name.lowercase())) return@mapNotNull null
			val rows = q.entries.filter { it.id.isNotEmpty() }.take(MAX_ENTRIES)
			if (rows.isEmpty()) null else SavedQueue(name, rows)
		}.take(MAX_SAVED).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
	}

	fun parseSaved(json: String): List<SavedQueue> = runCatching {
		val o = org.json.JSONObject(json)
		normalizeSaved(o.keys().asSequence().map { name ->
			val a = o.optJSONArray(name) ?: org.json.JSONArray()
			SavedQueue(name, (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { e -> Entry.fromJson(e) } })
		}.toList())
	}.getOrDefault(emptyList())

	fun toJsonSaved(list: List<SavedQueue>): String {
		val o = org.json.JSONObject()
		for (q in normalizeSaved(list)) o.put(q.name, org.json.JSONArray(q.entries.map { it.toJson() }))
		return o.toString()
	}

	/**
	 * Saves [entries] under [name] (desktop save_named). Throws IllegalArgumentException with
	 * "bad" (bad name, or no valid recording), "exists" (name taken and [replace] is false) or
	 * "full" (a new name would pass [MAX_SAVED]; replacing an existing name is always allowed).
	 */
	fun saveNamed(saved: List<SavedQueue>, name: String, entries: List<Entry>, replace: Boolean = false): List<SavedQueue> {
		val rows = entries.filter { it.id.isNotEmpty() }.take(MAX_ENTRIES)
		val n = cleanSavedName(name)
		require(n != null && rows.size == entries.size && rows.isNotEmpty()) { "bad" }
		val queues = normalizeSaved(saved)
		val existing = queues.firstOrNull { it.name.lowercase() == n!!.lowercase() }
		if (existing != null) {
			require(replace) { "exists" }
			return normalizeSaved(queues.filter { it != existing } + SavedQueue(n, rows))
		}
		require(queues.size < MAX_SAVED) { "full" }
		return normalizeSaved(queues + SavedQueue(n!!, rows))
	}

	/** The entries saved under [name], or null when there is no such queue. Loading replaces the live queue. */
	fun loadNamed(saved: List<SavedQueue>, name: String): List<Entry>? =
		normalizeSaved(saved).firstOrNull { it.name == name }?.entries

	fun deleteNamed(saved: List<SavedQueue>, name: String): List<SavedQueue> =
		normalizeSaved(saved).filter { it.name != name }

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
