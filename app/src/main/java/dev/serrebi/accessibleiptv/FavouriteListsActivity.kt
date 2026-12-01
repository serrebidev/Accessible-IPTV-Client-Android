package dev.serrebi.accessibleiptv

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog

/** Named favourite lists: create, rename, delete, open, export and import (no URLs or logins leave the device). */
class FavouriteListsActivity : ListScreen() {
	private lateinit var adapter: RowAdapter<FavouriteLists.FavList>

	private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
		if (uri != null) readImport(uri)
	}

	private var exportText = ""
	private val exportTo = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
		if (uri != null) runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(exportText.toByteArray()) } }
			.onSuccess { status.status(getString(R.string.list_exported)) }
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		title = getString(R.string.favourite_lists)
		addButton(getString(R.string.add_list)) { askName(null) }
		addButton(getString(R.string.import_list)) { importFile.launch(arrayOf("application/json", "text/plain", "*/*")) }
		adapter = RowAdapter { l, row, l1, l2 ->
			l1.text = l.name
			l2.text = getString(R.string.list_channels_count, l.entries.size)
			bindRow(row, "${l1.text}, ${l2.text}", { openList(l) }, listOf(
				RowAction(getString(R.string.open_list)) { openList(l) },
				RowAction(getString(R.string.rename_list)) { askName(l) },
				RowAction(getString(R.string.export_list)) { exportList(l) },
				RowAction(getString(R.string.delete_list)) { confirmDelete(l) },
			))
		}
		list.adapter = adapter
		refresh()
	}

	override fun onResume() { super.onResume(); refresh() }

	private fun refresh() {
		val lists = app.prefs.favouriteLists
		adapter.submit(lists)
		heading.text = getString(R.string.favourite_lists_count, lists.size)
		if (lists.isEmpty()) status.status(getString(R.string.no_favourite_lists))
	}

	private fun openList(l: FavouriteLists.FavList) = startActivity(Intent(this, FavListChannelsActivity::class.java).putExtra("id", l.id))

	private fun askName(existing: FavouriteLists.FavList?) {
		if (existing == null && app.prefs.favouriteLists.size >= FavouriteLists.MAX_LISTS) { status.status(getString(R.string.list_limit)); return }
		val input = EditText(this).apply { hint = getString(R.string.list_name_hint); setText(existing?.name ?: "") }
		AlertDialog.Builder(this).setTitle(if (existing == null) R.string.add_list else R.string.rename_list).setView(input)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				runCatching {
					if (existing == null) app.prefs.favouriteLists = FavouriteLists.create(app.prefs.favouriteLists, input.text.toString())
					else {
						val name = FavouriteLists.cleanName(input.text.toString())
						require(app.prefs.favouriteLists.none { it.id != existing.id && it.name.lowercase() == name.lowercase() }) { "Name exists" }
						app.prefs.favouriteLists = app.prefs.favouriteLists.map { if (it.id == existing.id) it.copy(name = name) else it }
					}
				}.onFailure { status.status(getString(if (it.message == "Name exists") R.string.name_exists else R.string.list_name_invalid)) }
				refresh()
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun confirmDelete(l: FavouriteLists.FavList) {
		AlertDialog.Builder(this).setTitle(R.string.delete_list).setMessage(l.name)
			.setPositiveButton(R.string.delete) { _, _ ->
				app.prefs.favouriteLists = app.prefs.favouriteLists.filter { it.id != l.id }
				refresh()
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun exportList(l: FavouriteLists.FavList) {
		exportText = FavouriteLists.exportJson(l, app.channels)
		exportTo.launch("favourites.json")
	}

	private fun readImport(uri: Uri) {
		val text = runCatching { contentResolver.openInputStream(uri)?.readBytes()?.toString(Charsets.UTF_8) }.getOrNull()
		val imported = text?.let { runCatching { FavouriteLists.parseExport(it) }.getOrNull() }
		if (imported == null) { status.status(getString(R.string.import_failed)); return }
		val input = EditText(this).apply { hint = getString(R.string.list_name_hint); setText(imported.name) }
		AlertDialog.Builder(this).setTitle(R.string.import_list).setView(input)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				runCatching {
					val created = FavouriteLists.create(app.prefs.favouriteLists, input.text.toString())
					val newId = created.last().id
					val entries = FavouriteLists.matchImported(imported.entries, app.channels)
					app.prefs.favouriteLists = created.map { if (it.id == newId) it.copy(entries = entries) else it }
					status.status(getString(R.string.list_imported, input.text.toString()))
				}.onFailure { status.status(getString(R.string.import_failed)) }
				refresh()
			}
			.setNegativeButton(android.R.string.cancel, null).show()
	}
}

/** One named list's channels, in order. Missing channels stay listed, unavailable, and can be relinked. */
class FavListChannelsActivity : ListScreen() {
	private lateinit var adapter: RowAdapter<Pair<FavouriteLists.Entry, Channel?>>
	private var listId = ""

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		listId = intent.getStringExtra("id") ?: ""
		adapter = RowAdapter { (entry, ch), row, l1, l2 ->
			l1.text = entry.name.ifEmpty { ch?.name ?: "" }
			l2.text = if (ch == null) getString(R.string.unavailable_channel) else ch.group
			val actions = ArrayList<RowAction>()
			actions += RowAction(getString(R.string.move_up)) { move(entry, -1) }
			actions += RowAction(getString(R.string.move_down)) { move(entry, 1) }
			actions += RowAction(getString(R.string.remove_from_list)) {
				app.prefs.favouriteLists = FavouriteLists.removeEntry(app.prefs.favouriteLists, listId, entry.key); refresh()
			}
			if (ch == null) actions += RowAction(getString(R.string.relink)) { askRelink(entry) }
			bindRow(row, "${l1.text}, ${l2.text}", {
				if (ch != null) Player.open(this, ch, status) else status.status(getString(R.string.unavailable_channel))
			}, actions)
		}
		list.adapter = adapter
		refresh()
	}

	override fun onResume() { super.onResume(); refresh() }

	private fun current(): FavouriteLists.FavList? = app.prefs.favouriteLists.firstOrNull { it.id == listId }

	private fun refresh() {
		val l = current()
		if (l == null) { finish(); return }
		title = l.name
		val resolved = FavouriteLists.resolve(l, app.channels)
		adapter.submit(resolved)
		heading.text = getString(R.string.list_channels_count, resolved.size)
		if (resolved.isEmpty()) status.status(getString(R.string.list_empty))
	}

	private fun move(entry: FavouriteLists.Entry, delta: Int) {
		app.prefs.favouriteLists = FavouriteLists.move(app.prefs.favouriteLists, listId, entry.key, delta)
		refresh()
	}

	/** Relink: pick the replacement from every live channel; the entry keeps its place. */
	private fun askRelink(entry: FavouriteLists.Entry) {
		val live = app.channels.filter { it.isLive }
		AlertDialog.Builder(this).setTitle(R.string.relink)
			.setItems(live.map { it.name }.toTypedArray()) { _, which ->
				runCatching { app.prefs.favouriteLists = FavouriteLists.relink(app.prefs.favouriteLists, listId, entry.key, live[which]) }
					.onFailure { status.status(getString(R.string.already_in_list)) }
				refresh()
			}.show()
	}
}
