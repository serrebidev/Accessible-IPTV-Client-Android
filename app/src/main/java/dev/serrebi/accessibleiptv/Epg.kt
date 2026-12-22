package dev.serrebi.accessibleiptv

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Xml
import org.xmlpull.v1.XmlPullParser

/**
 * Guide storage. Programmes are keyed by the XMLTV channel id; a channel finds its
 * guide by tvg-id first, then by a normalised name.
 */
class Epg(context: Context) : SQLiteOpenHelper(context, "epg.db", null, 2) {
	// Channel rows read now/next on the main thread while an import holds a write
	// transaction open for minutes of download. Without WAL those reads wait: ANR.
	init { setWriteAheadLoggingEnabled(true) }

	/** Not `this`: getReadableDatabase locks the helper itself, so @Synchronized import blocked every read. */
	private val importLock = Any()

	override fun onCreate(db: SQLiteDatabase) {
		db.execSQL("CREATE TABLE prog (ch TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL, title TEXT, descr TEXT)")
		db.execSQL("CREATE INDEX prog_ch ON prog (ch, start)")
		db.execSQL("CREATE INDEX prog_time ON prog (start, stop)")
		db.execSQL("CREATE TABLE gch (id TEXT PRIMARY KEY, namekey TEXT, display TEXT)")
	}

	override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
		// v2 adds the guide channel display name the assignment picker shows.
		if (oldVersion < 2) runCatching { db.execSQL("ALTER TABLE gch ADD COLUMN display TEXT") }
	}

	/** Manual guide assignments, wired to Prefs by [App]; empty in tests that do not set it. */
	var overrides: () -> Map<String, String> = { emptyMap() }

	@Volatile private var byId: Map<String, String> = emptyMap()
	@Volatile private var byName: Map<String, String> = emptyMap()

	/** Reloads the channel lookup tables; call after an import or on start. */
	fun loadIndex() {
		val ids = HashMap<String, String>()
		val names = HashMap<String, String>()
		readableDatabase.rawQuery("SELECT id, namekey FROM gch", null).use { c ->
			while (c.moveToNext()) {
				ids[c.getString(0).lowercase()] = c.getString(0)
				c.getString(1)?.takeIf { it.isNotEmpty() }?.let { names.putIfAbsent(it, c.getString(0)) }
			}
		}
		byId = ids
		byName = names
	}

	fun guideId(ch: Channel): String? {
		// A manual assignment wins over automatic matching, and only that guide counts:
		// if it is not in the imported guide, the channel has no programmes.
		GuideAssign.assigned(overrides(), ch)?.let { return byId[it.lowercase()] }
		return ch.tvgId.takeIf { it.isNotEmpty() }?.let { byId[it.lowercase()] } ?: byName[Xmltv.nameKey(ch.name)]
	}

	/** Every imported guide channel as (id, display name), sorted by name then id, for the assignment picker. */
	fun guideChannels(): List<Pair<String, String>> {
		val out = ArrayList<Pair<String, String>>()
		readableDatabase.rawQuery("SELECT id, display FROM gch", null).use { c ->
			while (c.moveToNext()) out += c.getString(0) to c.getString(1).orEmpty().ifEmpty { c.getString(0) }
		}
		return out.sortedWith(compareBy({ it.second.lowercase() }, { it.first.lowercase() }))
	}

	val hasGuide get() = byId.isNotEmpty()

	data class NowNext(val now: Programme?, val next: Programme?) {
		val isEmpty get() = now == null && next == null
	}

	/** The programme on now and the one after it. In a gap there is no "now", only a next. */
	fun nowNext(ch: Channel, now: Long = System.currentTimeMillis()): NowNext {
		val id = guideId(ch) ?: return NowNext(null, null)
		val two = query("SELECT start, stop, title, descr FROM prog WHERE ch=? AND stop>? ORDER BY start LIMIT 2", arrayOf(id, now.toString()), ch)
		val first = two.getOrNull(0)
		return if (first != null && first.start <= now) NowNext(first, two.getOrNull(1)) else NowNext(null, first)
	}

	fun schedule(ch: Channel, from: Long, to: Long): List<Programme> {
		val id = guideId(ch) ?: return emptyList()
		return query("SELECT start, stop, title, descr FROM prog WHERE ch=? AND stop>? AND start<? ORDER BY start", arrayOf(id, from.toString(), to.toString()), ch)
	}

	/** Everything airing now, paired with the first playlist channel that uses each guide. */
	fun onNow(channels: List<Channel>, now: Long = System.currentTimeMillis()): List<Pair<Programme, Channel>> = atTime(channels, now)

	/**
	 * Programme Guide by Time: everything airing at [at], paired with the first playlist
	 * channel that uses each guide. [favouritesOnly] keeps favourite channels only.
	 */
	fun atTime(channels: List<Channel>, at: Long, favouritesOnly: Boolean = false, favourites: Set<String> = emptySet()): List<Pair<Programme, Channel>> {
		val chByGuide = HashMap<String, Channel>()
		for (c in channels) {
			if (favouritesOnly && c.key !in favourites) continue
			guideId(c)?.let { chByGuide.putIfAbsent(it, c) }
		}
		val out = ArrayList<Pair<Programme, Channel>>()
		readableDatabase.rawQuery("SELECT ch, start, stop, title, descr FROM prog WHERE start<=? AND stop>?", arrayOf(at.toString(), at.toString())).use { c ->
			while (c.moveToNext()) {
				val ch = chByGuide[c.getString(0)] ?: continue
				out += Programme(ch.key, c.getLong(1), c.getLong(2), c.getString(3).orEmpty(), c.getString(4).orEmpty(), ch.name) to ch
			}
		}
		return out.sortedBy { it.first.title.lowercase() }
	}

	/** Guide search: programmes not yet over whose title or description holds [q]. */
	fun search(q: String, channels: List<Channel>, now: Long = System.currentTimeMillis()): List<Pair<Programme, Channel>> {
		val chByGuide = HashMap<String, Channel>()
		for (c in channels) guideId(c)?.let { chByGuide.putIfAbsent(it, c) }
		val like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
		val out = ArrayList<Pair<Programme, Channel>>()
		readableDatabase.rawQuery(
			"SELECT ch, start, stop, title, descr FROM prog WHERE stop>? AND (title LIKE ? ESCAPE '\\' OR descr LIKE ? ESCAPE '\\') ORDER BY start LIMIT $SEARCH_LIMIT",
			arrayOf(now.toString(), like, like),
		).use { c ->
			while (c.moveToNext()) {
				val ch = chByGuide[c.getString(0)] ?: continue
				out += Programme(ch.key, c.getLong(1), c.getLong(2), c.getString(3).orEmpty(), c.getString(4).orEmpty(), ch.name) to ch
			}
		}
		return out
	}

	private fun query(sql: String, args: Array<String>, ch: Channel) = buildList {
		readableDatabase.rawQuery(sql, args).use { c ->
			while (c.moveToNext()) add(Programme(ch.key, c.getLong(0), c.getLong(1), c.getString(2).orEmpty(), c.getString(3).orEmpty(), ch.name))
		}
	}

	/**
	 * Replaces the guide with [urls]. Only guide channels some playlist channel can match
	 * are kept, inside [fromMs, toMs]: a 150 MB national guide stays small on a phone.
	 * [progress] gets a programme count now and then.
	 */
	/** Advances [p]; true at </[tag]>. A file cut off mid-element throws instead of spinning at the end. */
	private fun endOf(p: XmlPullParser, tag: String, depth: Int = 2): Boolean = when (p.next()) {
		XmlPullParser.END_TAG -> p.name == tag && p.depth == depth
		XmlPullParser.END_DOCUMENT -> throw java.io.IOException("Guide ended early")
		else -> false
	}

	fun import(urls: List<String>, channels: List<Channel>, fromMs: Long, toMs: Long, progress: (Int) -> Unit): Int = synchronized(importLock) {
		val wantIds = channels.mapNotNullTo(HashSet()) { it.tvgId.lowercase().ifEmpty { null } }
		val wantNames = channels.mapTo(HashSet()) { Xmltv.nameKey(it.name) }
		// Assigned guide channels are kept too, even when nothing matches them automatically.
		val assignedIds = channels.mapNotNull { GuideAssign.assigned(overrides(), it) }
		wantIds += assignedIds.map { it.lowercase() }
		val db = writableDatabase
		// One transaction for the whole guide held ~185 MB of native memory and got the app
		// killed on a 2 GB TV. Small page cache, and commit every 20,000 programmes.
		db.execSQL("PRAGMA cache_size=-4000")
		// The new guide is built beside the old one and swapped in only when every URL has
		// been read: a dropped download must not leave the user with half a guide or none.
		db.execSQL("DROP TABLE IF EXISTS prog_new")
		db.execSQL("DROP TABLE IF EXISTS gch_new")
		db.execSQL("CREATE TABLE prog_new (ch TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL, title TEXT, descr TEXT)")
		db.execSQL("CREATE TABLE gch_new (id TEXT PRIMARY KEY, namekey TEXT, display TEXT)")
		// A channel id two guides both carry is taken from the first only; otherwise every
		// programme appears twice and "Now" and "Next" read the same show.
		val taken = HashSet<String>()
		db.beginTransaction()
		var count = 0
		try {
			val insProg = db.compileStatement("INSERT INTO prog_new (ch, start, stop, title, descr) VALUES (?,?,?,?,?)")
			val insCh = db.compileStatement("INSERT OR IGNORE INTO gch_new (id, namekey, display) VALUES (?,?,?)")
			var failures = 0
			for (url in urls) {
				val kept = HashSet<String>()
				val before = android.database.DatabaseUtils.longForQuery(db, "SELECT IFNULL(MAX(rowid), 0) FROM gch_new", null)
				try { Net.open(url).use { input ->
					val p = Xml.newPullParser()
					p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
					p.setInput(input, null)
					if (p.nextTag() != XmlPullParser.START_TAG || p.name != "tv") throw java.io.IOException("Not an XMLTV guide")
					var ev = p.eventType
					while (ev != XmlPullParser.END_DOCUMENT) {
						// Only direct children of <tv> are records (Python PR #52):
						// nested extension metadata reusing the record element
						// names must not rename channels or invent programmes.
						if (ev == XmlPullParser.START_TAG && p.depth == 2) when (p.name) {
							"channel" -> {
								val id = p.getAttributeValue(null, "id").orEmpty()
								val names = ArrayList<String>()
								val displays = ArrayList<String>()
								while (!endOf(p, "channel")) {
									if (p.eventType == XmlPullParser.START_TAG && p.depth == 3 && p.name == "display-name") { val d = p.nextText(); displays += d; names += Xmltv.nameKey(d) }
								}
								val match = id.lowercase() in wantIds || names.any { it in wantNames }
								if (id.isNotEmpty() && match && id !in taken) {
									kept += id
									insCh.bindString(1, id)
									insCh.bindString(2, names.firstOrNull { it in wantNames } ?: names.firstOrNull().orEmpty())
									insCh.bindString(3, displays.firstOrNull().orEmpty())
									insCh.executeInsert()
								}
							}
							"programme" -> {
								val id = p.getAttributeValue(null, "channel").orEmpty()
								// Skip unmatched channels before doing any work on their times.
								val start = if (id in kept) Xmltv.parseTime(p.getAttributeValue(null, "start")) else null
								val stop = if (start != null) Xmltv.parseTime(p.getAttributeValue(null, "stop")) else null
								if (start != null && stop != null && stop > fromMs && start < toMs) {
									var title = ""
									var desc = ""
									while (!endOf(p, "programme")) {
										if (p.eventType == XmlPullParser.START_TAG && p.depth == 3) when (p.name) {
											"title" -> if (title.isEmpty()) title = p.nextText()
											"desc" -> if (desc.isEmpty()) desc = p.nextText()
										}
									}
									insProg.bindString(1, id); insProg.bindLong(2, start); insProg.bindLong(3, stop)
									insProg.bindString(4, title); insProg.bindString(5, desc)
									insProg.executeInsert()
									if (++count % 20_000 == 0) {
										db.setTransactionSuccessful()
										db.endTransaction()
										db.beginTransaction()
										progress(count)
									}
								}
							}
						}
						ev = p.next()
					}
				} } catch (e: Exception) {
					// One dead address must not keep the other guides out. Only when all fail does the import.
					if (++failures == urls.size) throw e
					android.util.Log.w("AiptvEpg", "A guide could not be read: ${e.javaClass.simpleName}")
					db.execSQL("DELETE FROM prog_new WHERE ch IN (SELECT id FROM gch_new WHERE rowid > $before)")
					db.execSQL("DELETE FROM gch_new WHERE rowid > $before")
					continue
				}
				taken += kept
			}
			// The guide that failed keeps what it had until it can be read again.
			if (failures > 0) {
				db.execSQL("INSERT INTO prog_new SELECT ch, start, stop, title, descr FROM prog WHERE stop > $fromMs AND ch NOT IN (SELECT id FROM gch_new)")
				db.execSQL("INSERT OR IGNORE INTO gch_new SELECT id, namekey, display FROM gch")
			}
			db.setTransactionSuccessful()
		} catch (e: Exception) {
			db.endTransaction()
			runCatching { db.execSQL("DROP TABLE IF EXISTS prog_new"); db.execSQL("DROP TABLE IF EXISTS gch_new") }
			throw e
		}
		db.endTransaction()
		try {
			db.beginTransaction()
			try {
				db.execSQL("DROP TABLE prog")
				db.execSQL("DROP TABLE gch")
				db.execSQL("ALTER TABLE prog_new RENAME TO prog")
				db.execSQL("ALTER TABLE gch_new RENAME TO gch")
				// Indexes after the bulk insert: faster than keeping them up to date row by row.
				db.execSQL("CREATE INDEX prog_ch ON prog (ch, start)")
				db.execSQL("CREATE INDEX prog_time ON prog (start, stop)")
				db.setTransactionSuccessful()
			} finally {
				db.endTransaction()
			}
		} catch (e: Exception) {
			// Rolled back, the old guide is back: drop the staging copy instead of leaving it on disk.
			runCatching { db.execSQL("DROP TABLE IF EXISTS prog_new"); db.execSQL("DROP TABLE IF EXISTS gch_new") }
			throw e
		}
		loadIndex()
		return count
	}

	companion object {
		/** [search] gives at most this many rows; the guide screen says so when the list is cut. */
		const val SEARCH_LIMIT = 500
	}
}
