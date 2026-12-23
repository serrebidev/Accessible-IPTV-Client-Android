package dev.serrebi.accessibleiptv

import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Saved programme searches: list, add (all channels, one channel, or a favourite list snapshot), delete, view results. */
class SavedSearchesActivity : ListScreen() {
	private lateinit var adapter: RowAdapter<SavedSearches.Search>

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		title = getString(R.string.saved_searches)
		addButton(getString(R.string.add_search)) { askAdd() }
		adapter = RowAdapter { s, row, l1, l2 ->
			l1.text = s.query
			l2.text = when {
				s.channelKeys.isEmpty() -> getString(R.string.all_channels_search)
				s.channelKeys.size == 1 -> getString(R.string.one_channel_search)
				else -> getString(R.string.list_snapshot_search, s.channelKeys.size)
			}
			bindRow(row, "${l1.text}, ${l2.text}", { showResults(s) }, listOf(
				RowAction(getString(R.string.view_results)) { showResults(s) },
				RowAction(getString(R.string.delete_search)) { confirmDelete(s) },
			))
		}
		list.adapter = adapter
		refresh()
	}

	override fun onResume() { super.onResume(); refresh() }

	private fun refresh() {
		val searches = app.prefs.savedSearches
		adapter.submit(searches)
		heading.text = getString(R.string.saved_searches_count, searches.size)
		if (searches.isEmpty()) status.status(getString(R.string.no_saved_searches))
	}

	private fun askAdd() {
		if (app.prefs.savedSearches.size >= SavedSearches.MAX) { status.status(getString(R.string.search_limit_reached)); return }
		val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 8) }
		val input = EditText(this).apply { hint = getString(R.string.search_words) }
		val desc = CheckBox(this).apply { text = getString(R.string.search_descriptions) }
		box.addView(input); box.addView(desc)
		AlertDialog.Builder(this).setTitle(R.string.add_search).setView(box)
			.setPositiveButton(R.string.add_search) { _, _ ->
				val s = SavedSearches.newSearch(input.text.toString(), desc.isChecked)
				if (s == null) { status.status(getString(R.string.search_too_short)); return@setPositiveButton }
				askScope(s)
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	/** Scope: all channels, the channel this screen was opened for, or a snapshot of a favourite list. */
	private fun askScope(s: SavedSearches.Search) {
		val lists = app.prefs.favouriteLists
		val channelKey = intent.getStringExtra("channelKey").orEmpty()
		val labels = ArrayList<String>()
		labels += getString(R.string.all_channels_search)
		if (channelKey.isNotEmpty()) labels += getString(R.string.one_channel_search)
		lists.forEach { labels += it.name }
		AlertDialog.Builder(this).setTitle(R.string.scope)
			.setItems(labels.toTypedArray()) { _, which ->
				val scoped = when {
					which == 0 -> s
					channelKey.isNotEmpty() && which == 1 -> s.copy(channelKeys = setOf(channelKey))
					else -> {
						val list = lists[which - if (channelKey.isNotEmpty()) 2 else 1]
						val byKey = app.channels.filter { it.isLive }.associateBy { it.key }
						val keys = FavouriteLists.resolve(list, app.channels).mapNotNull { (_, ch) -> ch?.key }.toSet()
						if (keys.isEmpty() && list.entries.isNotEmpty()) { status.status(getString(R.string.no_matches)); return@setItems }
						s.copy(channelKeys = keys)
					}
				}
				app.prefs.savedSearches = app.prefs.savedSearches + scoped
				refresh()
				status.status(getString(R.string.saved_search_added, scoped.query))
			}.show()
	}

	private fun confirmDelete(s: SavedSearches.Search) {
		AlertDialog.Builder(this).setTitle(R.string.delete_search).setMessage(s.query)
			.setPositiveButton(R.string.delete) { _, _ ->
				app.prefs.savedSearches = app.prefs.savedSearches.filter { it.id != s.id }
				refresh()
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showResults(s: SavedSearches.Search) {
		startActivity(SavedSearchResultsActivity.intent(this, s))
	}
}

/** One saved search's matches, with the usual programme actions: record, remind, details. */
class SavedSearchResultsActivity : ListScreen() {
	private lateinit var adapter: RowAdapter<Programme>

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		title = getString(R.string.search_results)
		adapter = RowAdapter { p, row, l1, l2 ->
			l1.text = p.title
			l2.text = getString(R.string.programme_on, p.channelName, Format.dateTime(p.start))
			val actions = ArrayList<RowAction>()
			if (p.description.isNotBlank()) actions += RowAction(getString(R.string.programme_details)) { alert(p.title, p.description) }
			actions += RowAction(getString(R.string.schedule_recording)) {
				status.status(if (Recorder.schedule(this, channelFor(p), p.title, p.start, p.stop)) getString(R.string.recording_scheduled, p.title, Format.dateTime(p.start)) else getString(R.string.recording_limit_reached))
			}
			actions += RowAction(getString(R.string.remind_me)) {
				status.status(getString(if (Reminders.add(this, p, channelFor(p))) R.string.reminder_set else R.string.reminder_failed, p.title, Format.dateTime(p.start)))
			}
			bindRow(row, "${l1.text}, ${l2.text}", { alert(p.title, p.description.ifBlank { l2.text.toString() }) }, actions)
		}
		list.adapter = adapter
		status.status(getString(R.string.loading))
		lifecycleScope.launch {
			// Searched here, not handed over in the Intent: a big guide does not fit in one and crashed the app.
			val outcome = withContext(Dispatchers.IO) { find(search()) }
			adapter.submit(outcome.matches)
			heading.text = getString(R.string.search_results_count, outcome.matches.size)
			status.status(when {
				outcome.truncated -> getString(R.string.matches_truncated)
				outcome.matches.isEmpty() -> getString(R.string.no_matches)
				else -> heading.text.toString()
			})
		}
	}

	private fun find(s: SavedSearches.Search): SavedSearches.Outcome {
		val now = System.currentTimeMillis()
		val found = ArrayList<Programme>()
		for (ch in app.channels) {
			if (!ch.isLive || (s.channelKeys.isNotEmpty() && ch.key !in s.channelKeys)) continue
			found += SavedSearches.match(s, app.epg.schedule(ch, now, now + SavedSearches.WINDOW_MS), now).matches
		}
		return SavedSearches.match(s, found, now)
	}

	private fun channelFor(p: Programme): Channel = app.channels.firstOrNull { it.key == p.channelKey }
		?: Channel("", p.channelKey, p.channelName, "", "")

	private fun search(): SavedSearches.Search = SavedSearches.Search(
		intent.getStringExtra("id") ?: "", intent.getStringExtra("q") ?: "", intent.getBooleanExtra("d", false),
		(intent.getStringArrayExtra("ch") ?: emptyArray()).toSet(),
	)

	companion object {
		fun intent(c: android.content.Context, s: SavedSearches.Search): android.content.Intent =
			android.content.Intent(c, SavedSearchResultsActivity::class.java)
				.putExtra("id", s.id).putExtra("q", s.query).putExtra("d", s.description)
				.putExtra("ch", s.channelKeys.toTypedArray())
	}
}
