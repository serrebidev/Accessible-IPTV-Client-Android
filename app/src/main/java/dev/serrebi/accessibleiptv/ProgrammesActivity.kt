package dev.serrebi.accessibleiptv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What's on now, guide search across all channels, or one channel's guide with catch-up. */
class ProgrammesActivity : ListScreen() {
	/** One guide row: a day heading, or a programme under it. The iOS guide groups the same way. */
	private sealed interface Row {
		data class Day(val label: String) : Row
		data class Prog(val p: Programme, val ch: Channel) : Row
	}

	private lateinit var adapter: RowAdapter<Row>
	private var all: List<Row.Prog> = emptyList()
	/** [all] with a day heading in front of each day's run of programmes. */
	private var shown: List<Row> = emptyList()
	private var key: String? = null
	private var oneChannel = false
	private var searchMode = false
	private var byTimeAt = 0L
	private var byTimeFavOnly = false
	private var guideButton: Button? = null
	private var searchJob: Job? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val asked = intent.getStringExtra("key")
		key = asked
		searchMode = intent.getBooleanExtra("search", false)
		byTimeAt = intent.getLongExtra("at", 0L)
		byTimeFavOnly = intent.getBooleanExtra("favOnly", false)
		oneChannel = asked != null
		title = when {
			asked != null -> app.channel(asked)?.let { getString(R.string.guide_for, it.name) }.orEmpty()
			searchMode -> getString(R.string.search_guide)
			byTimeAt > 0L -> getString(R.string.guide_by_time)
			else -> getString(R.string.whats_on_now)
		}
		adapter = RowAdapter { item, row, l1, l2 ->
			when (item) {
				is Row.Day -> {
					// A day heading: one stop, read once, so heading navigation jumps a day at a time.
					l1.setTextAppearance(android.R.style.TextAppearance_Large)
					l2.text = ""
					bindRow(row, item.label, {}, emptyList())
					row.heading()
				}
				is Row.Prog -> {
					l1.setTextAppearance(android.R.style.TextAppearance_Medium)
					row.heading(false) // a recycled row must not stay a heading
					bindProgramme(item.p, item.ch, row, l1, l2)
				}
			}
		}
		list.adapter = adapter

		if (searchMode) {
			// Guide search queries the database as you type, debounced.
			enableFilter { q ->
				searchJob?.cancel()
				searchJob = lifecycleScope.launch {
					delay(400)
					if (!app.isLoaded(App.LIVE)) app.load(App.LIVE, force = false)
					all = if (q.length < 2) emptyList() else withContext(Dispatchers.IO) {
						app.epg.search(q, app.channels).map { (p, c) -> Row.Prog(p, c) }
					}
					show("")
					status.status(when {
						q.isEmpty() -> ""
						q.length < 2 -> getString(R.string.guide_search_hint)
						all.size >= Epg.SEARCH_LIMIT -> getString(R.string.results_limited, Epg.SEARCH_LIMIT)
						all.isEmpty() -> getString(R.string.no_matches)
						else -> resources.getQuantityString(R.plurals.programme_count, all.size, all.size)
					})
				}
			}
			heading.text = resources.getQuantityString(R.plurals.programme_count, 0, 0)
			return
		}
		if (!oneChannel) enableFilter { q -> show(q) }

		lifecycleScope.launch {
			loadGuide()
			startAtNow()
		}
	}

	override fun onResume() {
		super.onResume()
		// "On now" and the catch-up window go stale while the screen is away.
		if (this::adapter.isInitialized) adapter.notifyDataSetChanged()
	}

	/** Reads this screen's guide rows and shows them. Call from the main thread. */
	private suspend fun loadGuide() {
		status.status(getString(R.string.loading))
		// After Android killed the app, the restored screen has to load the channel list again.
		if (!app.isLoaded(App.LIVE)) app.load(App.LIVE, force = false)
		val ch = key?.let { app.channel(it) }
		if (key != null && ch == null) return finish()
		ch?.let { title = getString(R.string.guide_for, it.name) }
		all = withContext(Dispatchers.IO) {
			if (ch != null) {
				val now = System.currentTimeMillis()
				val back = if (ch.hasCatchup) maxOf(1, ch.catchupDays) else 0
				app.epg.schedule(ch, now - back * 86_400_000L, now + app.prefs.epgDaysAhead * 86_400_000L).map { Row.Prog(it, ch) }
			} else if (byTimeAt > 0L) app.epg.atTime(app.channels, byTimeAt, byTimeFavOnly, app.prefs.favorites).map { (p, c) -> Row.Prog(p, c) }
			else app.epg.onNow(app.channels).map { (p, c) -> Row.Prog(p, c) }
		}
		show("")
		status.status(if (all.isEmpty()) if (ch != null) getString(R.string.no_guide_for, ch.name) else getString(R.string.no_guide) else "")
	}

	/** Opens a channel's guide at the programme on now, with the reader there, as on iOS. */
	private fun startAtNow() {
		if (key == null) return
		val i = shown.indexOfFirst { ((it as? Row.Prog)?.p?.stop ?: 0L) > System.currentTimeMillis() }
		if (i <= 0) return
		list.scrollToPosition(i)
		list.post {
			list.findViewHolderForAdapterPosition(i)?.itemView
				?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
		}
	}

	private fun show(q: String) {
		val kept = if (q.isEmpty()) all else all.filter { it.p.title.contains(q, true) || it.ch.name.contains(q, true) }
		shown = withDayHeadings(kept)
		adapter.submit(shown)
		heading.text = resources.getQuantityString(R.plurals.programme_count, kept.size, kept.size)
		showGuideButton(all.isEmpty() && !searchMode)
	}

	/** [progs] in order, each day's run under its date, so TalkBack can jump a day at a time. */
	private fun withDayHeadings(progs: List<Row.Prog>): List<Row> {
		val out = ArrayList<Row>(progs.size + 4)
		var day = ""
		for (p in progs) {
			val date = Format.date(p.p.start)
			if (date != day) { day = date; out += Row.Day(date) }
			out += p
		}
		return out
	}

	/** An empty guide offers to fetch it, as the iOS guide does. */
	private fun showGuideButton(on: Boolean) {
		val bar = findViewById<LinearLayout>(R.id.buttons)
		if (!on && guideButton == null) return
		val b = guideButton ?: addButton(getString(R.string.import_guide)) { importGuide() }.also { guideButton = it }
		b.visibility = if (on) View.VISIBLE else View.GONE
		bar.visibility = if (on) View.VISIBLE else View.GONE
	}

	private fun importGuide() {
		status.status(getString(R.string.importing_guide))
		lifecycleScope.launch {
			try {
				val count = app.importGuide { }
				loadGuide()
				status.status(getString(if (count > 0) R.string.guide_imported else R.string.no_guide))
			} catch (e: Exception) {
				status.status(getString(R.string.guide_failed, e.message ?: e.javaClass.simpleName))
			}
		}
	}

	private fun catchupState(p: Programme, ch: Channel, now: Long) = p.stop <= now && ch.hasCatchup && Catchup.withinWindow(ch, p.start)

	private fun bindProgramme(p: Programme, ch: Channel, row: View, l1: TextView, l2: TextView) {
		val now = System.currentTimeMillis()
		val state = ArrayList<String>(2)
		// Rows on another day name their day, then what the programme is doing.
		if (Format.date(p.start) != Format.date(now)) state += Format.date(p.start)
		when {
			p.stop <= now -> state += getString(if (catchupState(p, ch, now)) R.string.catchup_available else R.string.ended)
			p.start <= now -> state += getString(R.string.on_now)
		}
		val stateText = state.joinToString(", ")
		l1.text = Format.programme(p)
		l2.text = listOf(if (oneChannel) "" else ch.name, stateText).filter { it.isNotEmpty() }.joinToString(", ")
		val speech = listOf(Format.programme(p), if (oneChannel) "" else ch.name, stateText).filter { it.isNotEmpty() }.joinToString(", ")
		val actions = ArrayList<RowAction>()
		if (p.description.isNotBlank()) actions += RowAction(getString(R.string.programme_details)) { alert(p.title, detailsText(p)) }
		actions += RowAction(getString(R.string.add_to_calendar)) { addToCalendar(p, ch) }
		if (p.stop > now) {
			actions += RowAction(getString(R.string.schedule_recording)) { schedule(p, ch) }
			actions += RowAction(getString(R.string.record_daily)) { scheduleRecurring(p, ch, RecurringRules.Kind.DAILY) }
			actions += RowAction(getString(R.string.record_weekly)) { scheduleRecurring(p, ch, RecurringRules.Kind.WEEKLY) }
			actions += RowAction(getString(R.string.record_series)) { scheduleRecurring(p, ch, RecurringRules.Kind.SERIES) }
		}
		if (p.start > now) actions += if (Reminders.has(this, ch.key, p.start)) {
			RowAction(getString(R.string.cancel_reminder)) {
				Reminders.all(this).firstOrNull { it.channelKey == ch.key && it.start == p.start }?.let { Reminders.cancel(this, it) }
				status.status(getString(R.string.reminder_cancelled, p.title))
				list.adapter?.notifyDataSetChanged()
			}
		} else {
			RowAction(getString(R.string.remind_me)) {
				status.status(getString(if (Reminders.add(this, p, ch)) R.string.reminder_set else R.string.reminder_failed, p.title, Format.dateTime(p.start)))
				Recorder.askNotifications(this)
				list.adapter?.notifyDataSetChanged()
			}
		}
		if (catchupState(p, ch, now)) actions += RowAction(getString(R.string.download)) {
			if (!Recorder.canDownload()) status.status(getString(R.string.stream_busy)) else withCatchup(p, ch) { url ->
				val low = Recorder.lowSpace(this)
				if (low != null) status.status(low)
				else if (Recorder.download(this, url, ch.name, p.title, expectMs = p.stop - p.start)) status.status(getString(R.string.downloading, p.title))
				else status.status(Recorder.lowSpace(this) ?: getString(R.string.recording_failed, p.title))
			}
		}
		if (!oneChannel) actions += RowAction(getString(R.string.channel_guide)) { startActivity(forChannel(this, ch)) }
		bindRow(row, speech, { open(p, ch) }, actions)
	}

	/**
	 * Hands the programme to the calendar app as a new event: title, channel as location,
	 * channel and description as the notes, start and end. The insert intent needs no
	 * calendar permission — the user confirms in the calendar app.
	 */
	private fun addToCalendar(p: Programme, ch: Channel) {
		val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
			.putExtra(CalendarContract.Events.TITLE, p.title)
			.putExtra(CalendarContract.Events.EVENT_LOCATION, ch.name)
			.putExtra(
				CalendarContract.Events.DESCRIPTION,
				listOf(ch.name, p.description.trim()).filter { it.isNotEmpty() }.joinToString("\n"),
			)
			.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, p.start)
			.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, p.stop)
		runCatching { startActivity(intent) }.onFailure { status.status(getString(R.string.no_calendar_app)) }
	}

	/** Title, day, times and the description, as the iOS guide reads a programme out. */
	private fun detailsText(p: Programme) = listOf("${Format.date(p.start)}, ${Format.programme(p)}", p.description.trim())
		.filter { it.isNotEmpty() }.joinToString("\n\n")

	private fun open(p: Programme, ch: Channel) {
		val now = System.currentTimeMillis()
		// A programme that has not started yet shows its details; recording it is a row action.
		if (p.start > now) { alert(p.title, detailsText(p)); return }
		if (p.stop > now) return Player.open(this, ch, status)
		withCatchup(p, ch) { url -> Player.play(this, url, "${ch.name}: ${p.title}", ch.key, catchup = true) }
	}

	/** Builds the archive URL off the main thread (Stalker asks the portal) and hands it on. */
	private fun withCatchup(p: Programme, ch: Channel, then: (String) -> Unit) {
		lifecycleScope.launch {
			val url = withContext(Dispatchers.IO) { runCatching { app.catchupUrl(ch, p.start, p.stop) }.getOrNull() }
			if (url == null) status.status(getString(R.string.no_catchup)) else then(url)
		}
	}

	/**
	 * Record Daily / Weekly / Series: expand the rule over this channel's guide, drop airings
	 * already scheduled, recording or recorded, and schedule the rest (limits still apply).
	 */
	private fun scheduleRecurring(p: Programme, ch: Channel, kind: RecurringRules.Kind) {
		lifecycleScope.launch {
			val now = System.currentTimeMillis()
			val airings = withContext(Dispatchers.IO) {
				val candidates = app.epg.schedule(ch, minOf(p.start, now), now + app.prefs.epgDaysAhead * 86_400_000L + 86_400_000L)
				RecurringRules.unseen(
					RecurringRules.expand(kind, p, candidates),
					Recorder.scheduled(this@ProgrammesActivity),
					Recorder.active.values.map { it.channelKey }.toSet(),
					Recorder.recorded(this@ProgrammesActivity),
					now,
					app.prefs.prePadMinutes * 60_000L,
					app.prefs.postPadMinutes * 60_000L,
				)
			}
			var done = 0
			for (a in airings) if (Recorder.schedule(this@ProgrammesActivity, ch, a.title, a.start, a.stop)) done++
			status.status(
				when {
					done > 0 -> getString(R.string.recordings_scheduled_count, done)
					airings.isNotEmpty() -> getString(R.string.recording_limit_reached)
					else -> getString(R.string.no_more_airings, p.title)
				},
			)
		}
	}

	private fun schedule(p: Programme, ch: Channel) {
		if (!Recorder.schedule(this, ch, p.title, p.start, p.stop)) {
			status.status(getString(R.string.recording_limit_reached))
			return
		}
		val alarms = !Recorder.canScheduleExact(this)
		// One status line: two writes in the same frame would leave only the last one announced,
		// so the alarm warning was never heard. Exact alarms need the user's say-so on
		// Android 12+; without it the start may drift.
		status.status(
			listOf(
				getString(R.string.recording_scheduled, p.title, Format.dateTime(p.start)),
				if (alarms) getString(R.string.exact_alarm_needed) else "",
			).filter { it.isNotEmpty() }.joinToString(" "),
		)
		if (alarms) runCatching { startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName"))) }
	}

	companion object {
		fun onNow(c: Context) = Intent(c, ProgrammesActivity::class.java)
		fun byTime(c: Context, at: Long, favouritesOnly: Boolean) = Intent(c, ProgrammesActivity::class.java)
			.putExtra("at", at).putExtra("favOnly", favouritesOnly)
		fun search(c: Context) = Intent(c, ProgrammesActivity::class.java).putExtra("search", true)
		fun forChannel(c: Context, ch: Channel) = Intent(c, ProgrammesActivity::class.java).putExtra("key", ch.key)
	}
}
