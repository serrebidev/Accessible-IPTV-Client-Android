package dev.serrebi.accessibleiptv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Assign Programme Guide: pick the guide channel for one live channel, by searching
 * name or guide id. "Use Automatic Matching" removes the assignment. Rows are one
 * focus stop, like every other list in the app.
 */
class AssignGuideActivity : ListScreen() {
	private lateinit var adapter: RowAdapter<Pair<String, String>>
	private var all: List<Pair<String, String>> = emptyList()
	private var channel: Channel? = null
	private var searchJob: Job? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		title = getString(R.string.assign_guide)
		adapter = RowAdapter { (id, name), row, l1, l2 ->
			l1.text = name
			l2.text = id
			bindRow(row, "$name, $id", { assign(id) }, emptyList())
		}
		list.adapter = adapter
		enableFilter { q ->
			searchJob?.cancel()
			searchJob = lifecycleScope.launch {
				delay(300)
				present(withContext(Dispatchers.Default) { GuideAssign.filter(all, q) })
			}
		}
		// The search field is this screen's lone filter field: its hint is its name.
		findViewById<android.widget.EditText>(R.id.filter).hint = getString(R.string.search_guide_channels)
		addButton(getString(R.string.use_automatic_matching)) { assign("") }
		status.status(getString(R.string.loading))
		lifecycleScope.launch {
			val key = intent.getStringExtra("key") ?: return@launch finish()
			val ch = app.findChannel(key, App.LIVE) ?: return@launch finish()
			channel = ch
			heading.text = getString(R.string.assigned_guide_is, GuideAssign.assigned(app.prefs.epgOverrides, ch) ?: getString(R.string.use_automatic_matching))
			all = withContext(Dispatchers.IO) { app.epg.guideChannels() }
			present(all)
			status.status(
				if (all.isEmpty()) getString(R.string.no_guide)
				else resources.getQuantityString(R.plurals.channel_count, all.size, all.size),
			)
		}
	}

	private fun present(shown: List<Pair<String, String>>) {
		adapter.submit(shown)
	}

	private fun assign(guideId: String) {
		val ch = channel ?: return
		app.prefs.setEpgOverride(ch, guideId)
		status.status(
			if (guideId.isBlank()) getString(R.string.guide_auto)
			else getString(R.string.guide_assigned, all.firstOrNull { it.first == guideId }?.let { "${it.second} [$guideId]" } ?: guideId),
		)
		finish()
	}

	companion object {
		fun forChannel(c: Context, ch: Channel) = Intent(c, AssignGuideActivity::class.java).putExtra("key", ch.key)
	}
}
