package dev.serrebi.accessibleiptv

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * Named favourite lists (desktop: View > Favourite Lists), separate from the plain favourites.
 * Up to [MAX_LISTS] ordered lists of [MAX_CHANNELS] channels each. An entry keys on
 * [GuideAssign.key] — a hash of the source id and the channel's stable identity, never a stream
 * address or login — so a channel that vanishes from its source stays in the list, shown
 * unavailable, until it comes back or is relinked. Export uses the desktop's
 * `accessible-iptv-favourites-v1` format: name, key and a hash of the guide id only.
 */
object FavouriteLists {
	const val MAX_LISTS = 50
	const val MAX_CHANNELS = 2000
	const val FORMAT = "accessible-iptv-favourites-v1"

	data class Entry(val key: String, val name: String, val guide: String = "") {
		fun toJson(): JSONObject = JSONObject().put("key", key).put("name", name).put("guide", guide)
		companion object {
			fun fromJson(o: JSONObject): Entry? {
				val k = o.optString("key")
				if (!k.matches(Regex("[a-f0-9]{64}"))) return null
				val g = o.optString("guide")
				if (g.isNotEmpty() && !g.matches(Regex("[a-f0-9]{64}"))) return null
				return Entry(k, safeName(o.optString("name")), g)
			}
		}
	}

	data class FavList(val id: String, val name: String, val entries: List<Entry>) {
		fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name)
			.put("entries", JSONArray(entries.map { it.toJson() }))
		companion object {
			fun fromJson(o: JSONObject): FavList? {
				val id = o.optString("id")
				if (!id.matches(Regex("[a-f0-9]{32}"))) return null
				val name = runCatching { cleanName(o.optString("name")) }.getOrNull() ?: return null
				val a = o.optJSONArray("entries") ?: JSONArray()
				val seen = HashSet<String>()
				val entries = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { e -> Entry.fromJson(e) } }
					.filter { seen.add(it.key) }.take(MAX_CHANNELS)
				return FavList(id, name, entries)
			}
		}
	}

	/** A list name of 1 to 80 characters, no control characters (desktop clean_name). */
	fun cleanName(value: String): String {
		val t = value.trim()
		require(t.isNotEmpty() && t.length <= 80 && t.none { it.code < 32 }) { "Enter a name of 1 to 80 characters." }
		return t
	}

	/** Names that carry no web address or login details (desktop public_name). */
	fun safeName(value: String): String {
		val t = value.trim().take(240)
		if (t.contains("://") || t.contains("www.", ignoreCase = true) || t.any { it.code < 32 }) return ""
		if (Regex("(?i)(password|token|cookie|authorization)\\s*:").containsMatchIn(t)) return ""
		return t
	}

	fun normalize(lists: List<FavList>): List<FavList> {
		val ids = HashSet<String>(); val names = HashSet<String>()
		return lists.filter { it.id.matches(Regex("[a-f0-9]{32}")) && ids.add(it.id) && names.add(it.name.lowercase()) }.take(MAX_LISTS)
			.map { it.copy(entries = it.entries.distinctBy { e -> e.key }.take(MAX_CHANNELS)) }
	}

	fun parse(json: String): List<FavList> = runCatching {
		val a = JSONArray(json)
		normalize((0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> FavList.fromJson(o) } })
	}.getOrDefault(emptyList())

	fun toJson(lists: List<FavList>): String = JSONArray(normalize(lists).map { it.toJson() }).toString()

	/** Creates a list; throws on a bad or duplicate name or when the limit is reached. */
	fun create(lists: List<FavList>, name: String): List<FavList> {
		val rows = normalize(lists)
		require(rows.size < MAX_LISTS) { "List limit" }
		val n = cleanName(name)
		require(rows.none { it.name.lowercase() == n.lowercase() }) { "Name exists" }
		return rows + FavList(UUID.randomUUID().toString().replace("-", ""), n, emptyList())
	}

	fun sha256(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

	/** The export guide reference: a hash of the channel's guide id, never the id itself. */
	fun guideKey(ch: Channel): String = ch.tvgId.trim().lowercase().takeIf { it.isNotEmpty() }?.let { sha256(it) } ?: ""

	/** The entry for a channel: its source-safe key, its safe name and its guide hash. */
	fun entryFor(ch: Channel): Entry = Entry(GuideAssign.key(ch), safeName(ch.name), guideKey(ch))

	/** Adds [ch] to the list [id]; false when it is already there. Throws when the list is full or gone. */
	fun add(lists: List<FavList>, id: String, ch: Channel): List<FavList> {
		val e = entryFor(ch)
		require(e.key.isNotEmpty()) { "Channel has no key" }
		return lists.map { l ->
			if (l.id != id) l else {
				require(l.entries.size < MAX_CHANNELS) { "List full" }
				if (l.entries.any { it.key == e.key }) return lists
				l.copy(entries = l.entries + e)
			}
		}.also { require(it.any { l -> l.id == id }) { "List gone" } }
	}

	fun removeEntry(lists: List<FavList>, id: String, key: String): List<FavList> =
		lists.map { if (it.id == id) it.copy(entries = it.entries.filter { e -> e.key != key }) else it }

	/** Moves one entry one step; returns the list unchanged at either end. */
	fun move(lists: List<FavList>, id: String, key: String, delta: Int): List<FavList> {
		require(delta == -1 || delta == 1) { "Invalid movement" }
		return lists.map { l ->
			if (l.id != id) l else {
				val i = l.entries.indexOfFirst { it.key == key }
				if (i < 0 || i + delta !in l.entries.indices) l
				else l.copy(entries = l.entries.toMutableList().also { it[i] = l.entries[i + delta]; it[i + delta] = l.entries[i] })
			}
		}
	}

	/** Replaces a missing entry in place, keeping its position (desktop relink). */
	fun relink(lists: List<FavList>, id: String, oldKey: String, ch: Channel): List<FavList> {
		val e = entryFor(ch)
		return lists.map { l ->
			if (l.id != id) l else {
				require(l.entries.none { it.key == e.key && it.key != oldKey }) { "Already in list" }
				l.copy(entries = l.entries.map { if (it.key == oldKey) e else it })
			}
		}
	}

	/** Each entry paired with the live channel it resolves to, or null when it is missing. */
	fun resolve(list: FavList, channels: List<Channel>): List<Pair<Entry, Channel?>> {
		val byKey = channels.filter { it.isLive }.associateBy { GuideAssign.key(it) }
		return list.entries.map { it to byKey[it.key] }
	}

	/** The desktop export document: format, list name and entries of name/key/guide only. */
	fun exportJson(list: FavList, channels: List<Channel>): String {
		val byKey = channels.filter { it.isLive }.associateBy { GuideAssign.key(it) }
		val entries = list.entries.map { e ->
			JSONObject().put("name", safeName(e.name)).put("key", e.key)
				.put("guide", byKey[e.key]?.let { guideKey(it) } ?: e.guide)
		}
		return JSONObject().put("format", FORMAT).put("name", safeName(list.name)).put("entries", JSONArray(entries)).toString(2)
	}

	data class Imported(val name: String, val entries: List<Entry>)

	/** Parses an export document; throws on anything that is not one. */
	fun parseExport(text: String): Imported {
		val o = JSONObject(text)
		require(o.optString("format") == FORMAT) { "Not a favourite list file" }
		val name = o.optString("name")
		require(safeName(name) == name && name.isNotEmpty()) { "Not a favourite list file" }
		cleanName(name)
		val a = o.optJSONArray("entries") ?: throw IllegalArgumentException("Not a favourite list file")
		require(a.length() <= MAX_CHANNELS) { "Not a favourite list file" }
		val seen = HashSet<String>()
		val entries = (0 until a.length()).map { i ->
			val e = a.optJSONObject(i) ?: throw IllegalArgumentException("Not a favourite list file")
			Entry.fromJson(e)?.takeIf { seen.add(it.key) } ?: throw IllegalArgumentException("Not a favourite list file")
		}
		return Imported(name, entries)
	}

	/**
	 * Matches imported entries against this device's channels: by key first, then by guide
	 * hash, then by name (desktop match). A matched entry takes the local channel's key;
	 * an unmatched one keeps its imported key and stays in the list, unavailable.
	 */
	fun matchImported(entries: List<Entry>, channels: List<Channel>): List<Entry> {
		val live = channels.filter { it.isLive }
		val byKey = live.associateBy { GuideAssign.key(it) }
		// An empty guide means "no guide reference": it is never a match key, or every
		// guide-less entry would collapse onto the one guide-less local channel.
		val byGuide = live.filter { guideKey(it).isNotEmpty() }.groupBy { guideKey(it) }
		val byName = live.groupBy { safeName(it.name).lowercase() }
		return entries.map { e ->
			val ch = byKey[e.key]
				?: (if (e.guide.isEmpty()) null else byGuide[e.guide]?.singleOrNull())
				?: byName[e.name.lowercase()]?.singleOrNull()
			if (ch == null) e else Entry(GuideAssign.key(ch), safeName(ch.name), guideKey(ch))
		}.distinctBy { it.key }
	}
}
