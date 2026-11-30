package dev.serrebi.accessibleiptv

import java.security.MessageDigest

/**
 * Manual guide assignments (desktop: Assign Programme Guide). The key is a SHA-256 of
 * the source id and the channel's stable identity, like the desktop's
 * channel_preferences key, so an assignment is saved per playlist source and survives
 * a playlist refresh. The identity uses the fields this app keeps stable across
 * refreshes: the provider entry id, the tvg-id and the name.
 */
object GuideAssign {
	/** The saved-assignment key for [ch], or "" when the channel has nothing to key on. */
	fun key(ch: Channel): String {
		val identity = listOf(ch.id, ch.tvgId, ch.name).map { it.trim() }.filter { it.isNotEmpty() }
			.joinToString("|") { it.replace("\\", "\\\\").replace("|", "\\|") }
		if (identity.isEmpty() || ch.sourceId.isEmpty()) return ""
		val raw = "[\"" + jsonEscape(ch.sourceId) + "\", \"" + jsonEscape(identity) + "\"]"
		return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
			.joinToString("") { "%02x".format(it) }
	}

	private fun jsonEscape(s: String): String = buildString {
		for (c in s) when (c) {
			'"' -> append("\\\"")
			'\\' -> append("\\\\")
			else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
		}
	}

	/** The guide id assigned to [ch] in [overrides], or null for automatic matching. */
	fun assigned(overrides: Map<String, String>, ch: Channel): String? =
		key(ch).takeIf { it.isNotEmpty() }?.let { overrides[it] }?.trim()?.takeIf { it.isNotEmpty() }

	/** Guide channels whose name or id contains every word of [query] (blank = all), in guide order. */
	fun filter(channels: List<Pair<String, String>>, query: String): List<Pair<String, String>> {
		val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
		if (words.isEmpty()) return channels
		return channels.filter { (id, name) -> val hay = (name + " " + id).lowercase(); words.all { it in hay } }
	}
}
