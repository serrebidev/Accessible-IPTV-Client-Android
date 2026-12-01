package dev.serrebi.accessibleiptv

import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.EditText
import androidx.appcompat.app.AlertDialog

/** Recordings in progress first (each with Stop), then scheduled ones, then saved files in Movies/AccessibleIPTV. */
class RecordingsActivity : ListScreen() {
	private sealed interface Item
	private data class Now(val a: Recorder.Active) : Item
	private data class Sched(val s: Recorder.Scheduled) : Item
	private data class Saved(val item: RecordingLibrary.Item) : Item

	private lateinit var adapter: RowAdapter<Item>
	private var showTrashed = false
	private var query = ""
	private var sort = RecordingLibrary.Sort.DATE

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		title = getString(R.string.recordings)
		addButton(getString(R.string.stop_all_recordings)) {
			Recorder.stopAll(this)
			status.status(getString(R.string.recordings_stopped))
		}
		addButton(getString(R.string.search_recordings)) { askSearch() }
		addButton(getString(R.string.sort_by)) { askSort() }
		addButton(getString(R.string.show_deleted)) { showTrashed = !showTrashed; refresh() }
		addButton(getString(R.string.playback_queue)) { startActivity(Intent(this, PlaybackQueueActivity::class.java)) }
		adapter = RowAdapter { item, row, l1, l2 ->
			when (item) {
				is Now -> {
					l1.text = item.a.label
					l2.text = if (item.a.end > 0) getString(R.string.recording_until, Format.time(item.a.end)) else getString(R.string.recording_now)
					val stop = { Recorder.stop(this, item.a.key); status.status(getString(R.string.recording_stopped, item.a.label)); list.postDelayed({ refresh() }, 500); Unit }
					bindRow(row, "${l1.text}, ${l2.text}", stop, listOf(RowAction(getString(R.string.stop_recording)) { stop() }))
				}
				is Sched -> {
					l1.text = listOf(item.s.title, item.s.name).filter { it.isNotBlank() }.joinToString(", ")
					l2.text = getString(R.string.scheduled_for, Format.dateTime(item.s.start), Format.time(item.s.end))
					bindRow(row, "${l1.text}, ${l2.text}", { confirmCancel(item.s) }, listOf(RowAction(getString(R.string.cancel_recording)) { confirmCancel(item.s) }))
				}
				is Saved -> bindSaved(item.item, row, l1, l2)
			}
		}
		list.adapter = adapter
	}

	private fun bindSaved(item: RecordingLibrary.Item, row: android.view.View, l1: android.widget.TextView, l2: android.widget.TextView) {
		val title = RecordingLibrary.displayTitle(item, app.prefs.recordingTitles)
		l1.text = title
		l2.text = getString(R.string.saved_on_size, Format.dateTime(item.added), Format.size(item.size))
		val uri = Uri.parse(item.id)
		if (item.trashed) {
			bindRow(row, "$title, ${l2.text}", { restore(item) }, listOf(
				RowAction(getString(R.string.restore_recording)) { restore(item) },
				RowAction(getString(R.string.delete)) { confirmDelete(item) },
			))
		} else {
			bindRow(row, "$title, ${l2.text}", { Player.play(this, item.id, title, "", catchup = true) }, listOf(
				RowAction(getString(R.string.rename_title)) { askRename(item) },
				RowAction(getString(R.string.add_to_queue)) {
					app.prefs.playbackQueue = PlaybackQueue.add(app.prefs.playbackQueue, listOf(PlaybackQueue.Entry(item.id, title)))
					status.status(getString(R.string.in_queue, app.prefs.playbackQueue.size))
				},
				RowAction(getString(R.string.move_to_trash)) {
					app.prefs.recordingTrash = app.prefs.recordingTrash + item.id
					status.status(getString(R.string.trashed, title))
					refresh()
				},
				RowAction(getString(R.string.delete)) { confirmDelete(item) },
			))
		}
	}

	private fun restore(item: RecordingLibrary.Item) {
		app.prefs.recordingTrash = app.prefs.recordingTrash - item.id
		status.status(getString(R.string.restored, RecordingLibrary.displayTitle(item, app.prefs.recordingTitles)))
		refresh()
	}

	private fun askRename(item: RecordingLibrary.Item) {
		val input = EditText(this).apply { hint = getString(R.string.title_hint); setText(RecordingLibrary.displayTitle(item, app.prefs.recordingTitles)) }
		AlertDialog.Builder(this).setTitle(R.string.rename_title).setView(input)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				runCatching { RecordingLibrary.cleanTitle(input.text.toString()) }
					.onSuccess { t ->
						app.prefs.recordingTitles = app.prefs.recordingTitles + (item.id to t)
						status.status(getString(R.string.recording_renamed, t))
						refresh()
					}
					.onFailure { status.status(getString(R.string.title_invalid)) }
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun askSearch() {
		val input = EditText(this).apply { hint = getString(R.string.search_recordings); setText(query) }
		AlertDialog.Builder(this).setTitle(R.string.search_recordings).setView(input)
			.setPositiveButton(android.R.string.ok) { _, _ -> query = input.text.toString(); refresh() }
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun askSort() {
		val labels = arrayOf(getString(R.string.sort_date), getString(R.string.sort_title), getString(R.string.sort_size))
		AlertDialog.Builder(this).setTitle(R.string.sort_by).setItems(labels) { _, which ->
			sort = RecordingLibrary.Sort.entries[which]
			refresh()
		}.show()
	}

	override fun onResume() {
		super.onResume()
		refresh()
	}

	private fun refresh() {
		if (showTrashed) {
			val files = RecordingLibrary.visible(saved(), true).map { Saved(it) }
			adapter.submit(files)
			heading.text = getString(R.string.deleted_recordings_count, files.size)
			return
		}
		val now = Recorder.active.values.sortedBy { it.started }.map { Now(it) }
		val sched = Recorder.scheduled(this).map { Sched(it) }
		val files = RecordingLibrary.visible(saved(), false).map { Saved(it) }
		adapter.submit(now + sched + files)
		heading.text = getString(R.string.recordings_heading, now.size, sched.size, files.size)
	}

	private fun saved(): List<RecordingLibrary.Item> {
		val out = ArrayList<RecordingLibrary.Item>()
		val coll = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
		contentResolver.query(
			coll, arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.SIZE),
			"${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("${Recorder.FOLDER}%"), "${MediaStore.Video.Media.DATE_ADDED} DESC",
		)?.use { c ->
			while (c.moveToNext()) {
				val uri = ContentUris.withAppendedId(coll, c.getLong(0)).toString()
				out += RecordingLibrary.Item(uri, c.getString(1), c.getString(1), c.getLong(2) * 1000, c.getLong(3), uri in app.prefs.recordingTrash)
			}
		}
		val searched = RecordingLibrary.search(out, app.prefs.recordingTitles, query)
		return RecordingLibrary.sort(searched, app.prefs.recordingTitles, sort)
	}

	private fun confirmCancel(s: Recorder.Scheduled) {
		AlertDialog.Builder(this).setTitle(R.string.cancel_recording).setMessage(getString(R.string.cancel_recording_q, s.title.ifBlank { s.name }))
			.setPositiveButton(R.string.cancel_recording) { _, _ -> Recorder.cancel(this, s.id); refresh(); status.status(getString(R.string.recording_cancelled)) }
			.setNegativeButton(R.string.keep, null).show()
	}

	private fun confirmDelete(s: Saved) = confirmDelete(s.item)

	/** Permanent deletion always asks first (desktop rule). */
	private fun confirmDelete(item: RecordingLibrary.Item) {
		val title = RecordingLibrary.displayTitle(item, app.prefs.recordingTitles)
		AlertDialog.Builder(this).setTitle(R.string.delete).setMessage(getString(R.string.delete_recording_q, title))
			.setPositiveButton(R.string.delete) { _, _ ->
				contentResolver.delete(Uri.parse(item.id), null, null)
				app.prefs.recordingTrash = app.prefs.recordingTrash - item.id
				app.prefs.recordingTitles = app.prefs.recordingTitles - item.id
				app.prefs.playbackQueue = app.prefs.playbackQueue.filter { it.id != item.id }
				refresh()
				status.status(getString(R.string.recording_deleted, title))
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}
}

/** The recording playback queue: reorder, remove, play, save under a name, load, delete. */
class PlaybackQueueActivity : ListScreen() {
	private lateinit var adapter: RowAdapter<PlaybackQueue.Entry>

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		title = getString(R.string.playback_queue)
		addButton(getString(R.string.play_queue)) {
			PlaybackQueue.start(this, app.prefs)
			status.status(getString(R.string.in_queue, app.prefs.playbackQueue.size))
		}
		addButton(getString(R.string.stop_after_current)) {
			PlaybackQueue.stopAfterCurrent = true
			status.status(getString(R.string.stop_after_current_set))
		}
		addButton(getString(R.string.save_queue)) { askSave() }
		addButton(getString(R.string.load_saved_queue)) { askLoad() }
		addButton(getString(R.string.delete_saved_queue)) { askDelete() }
		adapter = RowAdapter { e, row, l1, l2 ->
			val index = app.prefs.playbackQueue.indexOf(e)
			l1.text = e.name
			l2.text = getString(R.string.queue_position, index + 1, app.prefs.playbackQueue.size)
			bindRow(row, "${l1.text}, ${l2.text}", { }, listOf(
				RowAction(getString(R.string.move_up)) { edit(index, -1) },
				RowAction(getString(R.string.move_down)) { edit(index, 1) },
				RowAction(getString(R.string.remove_from_queue)) { edit(index, null) },
			))
		}
		list.adapter = adapter
		refresh()
	}

	override fun onResume() { super.onResume(); refresh() }

	/** Save the live queue under a name; a taken name asks before replacing (desktop Save Queue). */
	private fun askSave() {
		if (PlaybackQueue.playing) { status.status(getString(R.string.queue_playing_save)); return }
		val q = app.prefs.playbackQueue
		if (q.isEmpty()) { status.status(getString(R.string.queue_empty)); return }
		val saved = app.prefs.savedPlaybackQueues
		val input = EditText(this).apply { hint = getString(R.string.queue_name_hint) }
		AlertDialog.Builder(this).setTitle(R.string.save_queue).setView(input)
			.setPositiveButton(R.string.save_queue) { _, _ ->
				val name = input.text.toString()
				val existing = saved.firstOrNull { it.name.lowercase() == name.trim().lowercase() }
				if (existing == null && saved.size >= PlaybackQueue.MAX_SAVED) { status.status(getString(R.string.saved_queue_limit)); return@setPositiveButton }
				if (existing != null) {
					AlertDialog.Builder(this).setTitle(R.string.saved_playback_queues).setMessage(R.string.replace_saved_queue)
						.setPositiveButton(android.R.string.yes) { _, _ -> doSave(name, q, replace = true) }
						.setNegativeButton(android.R.string.cancel, null).show()
				} else doSave(name, q, replace = false)
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun doSave(name: String, q: List<PlaybackQueue.Entry>, replace: Boolean) {
		try {
			app.prefs.savedPlaybackQueues = PlaybackQueue.saveNamed(app.prefs.savedPlaybackQueues, name, q, replace)
			status.status(getString(R.string.queue_saved, PlaybackQueue.cleanSavedName(name) ?: name))
		} catch (e: IllegalArgumentException) {
			status.status(getString(when (e.message) {
				"full" -> R.string.saved_queue_limit
				"exists" -> R.string.queue_name_exists
				else -> R.string.queue_name_bad
			}))
		}
	}

	/** Pick a saved queue and load it; loading replaces the live queue (desktop Load Saved Queue). */
	private fun askLoad() {
		if (PlaybackQueue.playing) { status.status(getString(R.string.queue_playing_save)); return }
		val saved = app.prefs.savedPlaybackQueues
		if (saved.isEmpty()) { status.status(getString(R.string.no_saved_queues)); return }
		val names = saved.map { it.name }
		AlertDialog.Builder(this).setTitle(R.string.choose_saved_queue)
			.setItems(names.toTypedArray()) { _, which ->
				val name = names[which]
				val rows = PlaybackQueue.loadNamed(saved, name) ?: return@setItems
				if (app.prefs.playbackQueue.isNotEmpty()) {
					AlertDialog.Builder(this).setTitle(R.string.saved_playback_queues).setMessage(R.string.replace_current_queue)
						.setPositiveButton(android.R.string.yes) { _, _ -> doLoad(name, rows) }
						.setNegativeButton(android.R.string.cancel, null).show()
				} else doLoad(name, rows)
			}.show()
	}

	private fun doLoad(name: String, rows: List<PlaybackQueue.Entry>) {
		app.prefs.playbackQueue = rows
		refresh()
		status.status(getString(R.string.queue_loaded, name))
	}

	/** Pick a saved queue and delete it, after confirmation (desktop Delete Saved Queue). */
	private fun askDelete() {
		if (PlaybackQueue.playing) { status.status(getString(R.string.queue_playing_save)); return }
		val saved = app.prefs.savedPlaybackQueues
		if (saved.isEmpty()) { status.status(getString(R.string.no_saved_queues)); return }
		val names = saved.map { it.name }
		AlertDialog.Builder(this).setTitle(R.string.choose_saved_queue)
			.setItems(names.toTypedArray()) { _, which ->
				val name = names[which]
				AlertDialog.Builder(this).setTitle(R.string.delete_saved_queue).setMessage(getString(R.string.delete_this_queue, name))
					.setPositiveButton(R.string.delete) { _, _ ->
						app.prefs.savedPlaybackQueues = PlaybackQueue.deleteNamed(app.prefs.savedPlaybackQueues, name)
						status.status(getString(R.string.queue_deleted, name))
					}
					.setNegativeButton(android.R.string.cancel, null).show()
			}.show()
	}

	private fun edit(index: Int, delta: Int?) {
		if (index < 0) return
		app.prefs.playbackQueue = PlaybackQueue.edit(app.prefs.playbackQueue, index, delta)
		refresh()
	}

	private fun refresh() {
		val q = app.prefs.playbackQueue
		adapter.submit(q)
		heading.text = getString(R.string.in_queue, q.size)
		if (q.isEmpty()) status.status(getString(R.string.queue_empty))
	}
}
