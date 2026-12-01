package dev.serrebi.accessibleiptv

/**
 * Recording library tools (desktop: Recordings > Recording Library). Saved recordings can be
 * renamed (display title only — the file, its resume position and bookmarks are untouched),
 * searched, sorted, moved to a trash list and restored, or deleted permanently. The trash is a
 * marker on this device, not a file move: Android's media store owns the files, and a trashed
 * recording is hidden until restored or deleted for good.
 */
object RecordingLibrary {
	/** One saved recording as the library lists it. [id] is its media store URI string. */
	data class Item(val id: String, val name: String, val title: String, val added: Long, val size: Long, val trashed: Boolean = false)

	enum class Sort { DATE, TITLE, SIZE }

	/** The display title: the rename when one is saved, else the file name. */
	fun displayTitle(item: Item, titles: Map<String, String>): String = titles[item.id]?.takeIf { it.isNotBlank() } ?: item.name

	/** A rename of 1 to 240 characters, no control characters (desktop rename_title). */
	fun cleanTitle(value: String): String {
		val t = value.trim()
		require(t.isNotEmpty() && t.length <= 240 && t.none { it.code < 32 }) { "Enter a title of 1 to 240 characters." }
		return t
	}

	/** Title, channel-less file name or date text holds the query, case-insensitively. */
	fun search(items: List<Item>, titles: Map<String, String>, query: String): List<Item> {
		val q = query.trim().lowercase()
		if (q.isEmpty()) return items
		return items.filter { displayTitle(it, titles).lowercase().contains(q) || it.name.lowercase().contains(q) }
	}

	fun sort(items: List<Item>, titles: Map<String, String>, sort: Sort, descending: Boolean = true): List<Item> {
		val cmp = when (sort) {
			Sort.DATE -> compareBy<Item> { it.added }.thenBy { it.id }
			Sort.TITLE -> compareBy<Item> { displayTitle(it, titles).lowercase() }.thenBy { it.id }
			Sort.SIZE -> compareBy<Item> { it.size }.thenBy { it.id }
		}
		return items.sortedWith(if (descending) cmp.reversed() else cmp)
	}

	fun visible(items: List<Item>, showTrashed: Boolean): List<Item> = items.filter { it.trashed == showTrashed }
}

