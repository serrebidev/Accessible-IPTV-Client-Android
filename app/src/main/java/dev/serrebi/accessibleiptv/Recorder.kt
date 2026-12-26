package dev.serrebi.accessibleiptv

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Recording: a foreground service copies the live stream into Movies/AccessibleIPTV. */
object Recorder {
	const val NOTIF_CHANNEL = "recordings"
	const val FOLDER = "Movies/AccessibleIPTV"

	/** A recording or download is refused below this much free space at the recordings location. */
	const val MIN_FREE_BYTES = 256L * 1024 * 1024

	/** The threshold rule, pure so the unit tests can pin it. */
	fun enoughSpace(freeBytes: Long) = freeBytes >= MIN_FREE_BYTES

	/**
	 * Free bytes on the volume that holds Movies/AccessibleIPTV (where MediaStore writes):
	 * usable space of the first folder that exists on the way up from the Movies folder.
	 * Unknown reads as plenty: a probe failure must not refuse every recording.
	 */
	fun freeBytes(): Long = runCatching {
		val movies = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
		generateSequence(movies) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: Long.MAX_VALUE
	}.getOrDefault(Long.MAX_VALUE)

	/** The refusal line naming the free space, or null when a recording may start. */
	fun lowSpace(c: Context): String? {
		val free = freeBytes()
		return if (enoughSpace(free)) null
		else c.getString(R.string.not_enough_space, android.text.format.Formatter.formatShortFileSize(c, free))
	}

	data class Scheduled(val id: Int, val channelKey: String, val name: String, val title: String, val start: Long, val end: Long) {
		fun toJson() = JSONObject().put("id", id).put("ch", channelKey).put("n", name).put("t", title).put("s", start).put("e", end)
		companion object {
			fun fromJson(o: JSONObject) = Scheduled(o.getInt("id"), o.getString("ch"), o.getString("n"), o.optString("t"), o.getLong("s"), o.getLong("e"))
		}
	}

	/** A recording or download running now. [channelKey] is "" for downloads. */
	data class Active(val key: String, val label: String, val channelKey: String, val started: Long, val end: Long)

	/** What RecordService is writing right now, for the Recordings screen and the channel menus. */
	val active = ConcurrentHashMap<String, Active>()

	fun isRecording(channelKey: String) = active.containsKey(channelKey)

	/**
	 * One provider stream per device: true when this recording may start. Watching the same
	 * live channel shares its tap, so recording it needs nothing else; a live HLS channel and
	 * a download take the stream for themselves and are refused while anything else runs.
	 */
	fun canStart(ch: Channel): Boolean = when {
		!ch.isLive -> canDownload()
		LiveChannels.current(ch.key) != null -> true
		// A live HLS channel takes its own stream; the check covers both ids a channel can hold.
		else -> Streams.free(Streams.liveId(ch.key)) && Streams.free(Streams.hlsId(ch.key))
	}

	/** A download needs the one provider stream to itself: nothing else may be using it. */
	fun canDownload() = Streams.current() == null

	fun createChannel(c: Context) {
		c.getSystemService(NotificationManager::class.java).createNotificationChannel(
			NotificationChannel(NOTIF_CHANNEL, c.getString(R.string.recordings), NotificationManager.IMPORTANCE_LOW),
		)
	}

	/** Recordings of one account (source) running now, for the connection limit. */
	fun runningFor(sourceId: String) = active.values.count { RecordingLimits.sourceOf(it.channelKey) == sourceId && it.channelKey.isNotEmpty() }

	/** Finished recordings (newest last, capped), so series rules skip airings already recorded. */
	fun recorded(c: Context): List<RecordedEntry> =
		JSONArray(sp(c).getString("done", "[]")).let { a ->
			List(a.length()) { val o = a.getJSONObject(it); RecordedEntry(o.getString("ch"), o.optString("t"), o.getLong("s"), o.getLong("e")) }
		}

	fun noteRecorded(c: Context, channelKey: String, title: String, start: Long, end: Long) {
		if (channelKey.isEmpty() || end <= start) return
		val all = recorded(c) + RecordedEntry(channelKey, title, start, end)
		sp(c).edit { putString("done", JSONArray(all.takeLast(200).map { JSONObject().put("ch", it.channelKey).put("t", it.title).put("s", it.start).put("e", it.end) }).toString()) }
	}

	/** Starts recording now. [endMs] 0 = until stopped. False when refused for low space or the account's recording limit. */
	fun start(c: Context, ch: Channel, title: String, endMs: Long = 0, progStart: Long = 0): Boolean {
		if (lowSpace(c) != null) return false
		// The limit is checked again at start time: schedules made before the limit was
		// lowered, or several starting together, must not pass it. Recording the channel
		// already recording adds no connection.
		val limit = App.of(c).prefs.recordingLimit(ch.sourceId)
		if (!isRecording(ch.key) && !RecordingLimits.allowedNow(limit, runningFor(ch.sourceId))) return false
		val i = Intent(c, RecordService::class.java)
			.putExtra("key", ch.key).putExtra("url", ch.url).putExtra("name", ch.name)
			.putExtra("title", title).putExtra("end", endMs).putExtra("progStart", progStart)
		askNotifications(c)
		c.startForegroundService(i)
		return true
	}

	/** Saves a catch-up programme or any finite URL to a file (catch-up downloads). False when refused for low space. */
	fun download(c: Context, url: String, name: String, title: String, expectMs: Long = 0): Boolean {
		if (lowSpace(c) != null) return false
		askNotifications(c)
		c.startForegroundService(
			Intent(c, RecordService::class.java)
				.putExtra("key", "dl:" + url.hashCode()).putExtra("url", url).putExtra("name", name)
				.putExtra("title", title).putExtra("end", 0L).putExtra("expect", expectMs),
		)
		return true
	}

	/** Stops one recording or download; what was written is kept. */
	fun stop(c: Context, key: String) =
		c.startService(Intent(c, RecordService::class.java).setAction(RecordService.ACTION_STOP_ONE).putExtra("key", key))

	/**
	 * Desktop _catchup_download_is_truncated: some providers close a catch-up file part-way
	 * and the copy looks finished. Short by more than 10% of the programme = ended early.
	 */
	fun endedEarly(writtenMs: Long?, expectMs: Long) = expectMs > 0 && writtenMs != null && writtenMs < expectMs * 9 / 10

	/**
	 * Copies [open]'s stream into [out] until [done]. With [reconnect], a dropped or ended
	 * stream is opened again after [pauseMs] and appended to the same file; [maxMisses]
	 * tries in a row without a byte end it. True when anything was written.
	 * Output failures and finite-download read failures throw, never report success.
	 */
	fun copy(
		open: () -> java.io.InputStream,
		out: java.io.OutputStream,
		reconnect: Boolean,
		pauseMs: Long = 2_000,
		maxMisses: Int = 10,
		done: () -> Boolean,
	): Boolean {
		var wrote = false
		var misses = 0
		val buf = ByteArray(256 * 1024)
		while (!done()) {
			var got = false
			val input = try { open() } catch (e: java.io.IOException) {
				if (!reconnect) throw e
				null
			}
			if (input != null) try {
				while (!done()) {
					val n = try { input.read(buf) } catch (e: java.io.IOException) {
						if (!reconnect) throw e
						break
					}
					if (n < 0) break
					out.write(buf, 0, n)
					wrote = true
					got = true
				}
			} finally {
				try { input.close() } catch (e: java.io.IOException) { if (!reconnect) throw e }
			}
			if (!reconnect || done()) break
			misses = if (got) 0 else misses + 1
			if (misses >= maxMisses) break
			try { Thread.sleep(pauseMs) } catch (_: InterruptedException) { break }
		}
		return wrote
	}

	/** Android 13+: without this, a recording's notification, its Stop button and the "Saved" notice never show. */
	internal fun askNotifications(c: Context) {
		if (Build.VERSION.SDK_INT < 33 || c !is android.app.Activity) return
		if (c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
			c.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
		}
	}

	fun stopAll(c: Context) = c.startService(Intent(c, RecordService::class.java).setAction(RecordService.ACTION_STOP))

	private fun sp(c: Context) = c.getSharedPreferences("recordings", Context.MODE_PRIVATE)

	fun scheduled(c: Context): List<Scheduled> =
		JSONArray(sp(c).getString("list", "[]")).let { a -> List(a.length()) { Scheduled.fromJson(a.getJSONObject(it)) } }
			.filter { it.end > System.currentTimeMillis() }.sortedBy { it.start }

	private fun save(c: Context, list: List<Scheduled>) = sp(c).edit { putString("list", JSONArray(list.map { it.toJson() }).toString()) }

	fun canScheduleExact(c: Context) = Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

	/**
	 * Schedules [start, end] widened by the padding in Settings (desktop: 0 minutes before, 2 after).
	 * False when the account's recording connection limit would be passed at any point of the
	 * window, counting scheduled and running recordings of the same account. Scheduling the
	 * same programme twice is a no-op and counts as success.
	 */
	fun schedule(c: Context, ch: Channel, title: String, start: Long, end: Long): Boolean {
		val prefs = App.of(c).prefs
		// A series schedules several in one millisecond: a shared id would overwrite the first one's alarm.
		val used = scheduled(c).mapTo(HashSet()) { it.id }
		val s = Scheduled(
			generateSequence((System.currentTimeMillis() % Int.MAX_VALUE).toInt()) { it + 1 }.first { it !in used }, ch.key, ch.name, title,
			start - prefs.prePadMinutes * 60_000L, end + prefs.postPadMinutes * 60_000L,
		)
		// The same programme scheduled twice must not be recorded twice.
		if (scheduled(c).any { it.channelKey == s.channelKey && it.start == s.start && it.end == s.end }) return true
		val limit = prefs.recordingLimit(ch.sourceId)
		if (limit > 0) {
			val windows = scheduled(c).filter { RecordingLimits.sourceOf(it.channelKey) == ch.sourceId }.map { it.start to it.end } +
				active.values.filter { it.channelKey.isNotEmpty() && RecordingLimits.sourceOf(it.channelKey) == ch.sourceId }
					.map { it.started to if (it.end > 0) it.end else Long.MAX_VALUE }
			if (!RecordingLimits.allowed(limit, windows, s.start, s.end)) return false
		}
		save(c, scheduled(c) + s)
		arm(c, s)
		askNotifications(c)
		return true
	}

	/**
	 * When a running scheduled recording gives way to the next one: only its padding may be cut,
	 * never the programme itself. Null when the two programmes really overlap, or the running
	 * one has no end time.
	 */
	fun handoverAt(runningEnd: Long, nextStart: Long, prePadMs: Long, postPadMs: Long): Long? {
		if (runningEnd == 0L) return null
		val programmeEnd = runningEnd - postPadMs
		return if (programmeEnd > nextStart + prePadMs) null else maxOf(programmeEnd, nextStart)
	}

	private fun arm(c: Context, s: Scheduled) {
		val am = c.getSystemService(AlarmManager::class.java)
		val at = maxOf(System.currentTimeMillis() + 1000, s.start - 60_000) // a minute early: streams can be slow to start.
		if (canScheduleExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(c, s.id))
		else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(c, s.id))
	}

	/** Alarms do not survive a reboot; this puts them back. */
	class BootReceiver : BroadcastReceiver() {
		override fun onReceive(c: Context, intent: Intent) {
			if (intent.action == Intent.ACTION_BOOT_COMPLETED) { scheduled(c).forEach { arm(c, it) }; Reminders.rearm(c) }
		}
	}

	/** A recording that could not start or run says so, instead of silently not existing. */
	fun failed(c: Context, name: String) {
		runCatching {
			c.getSystemService(NotificationManager::class.java).notify(
				name.hashCode(),
				NotificationCompat.Builder(c, NOTIF_CHANNEL).setSmallIcon(android.R.drawable.stat_notify_error)
					.setContentTitle(c.getString(R.string.recording_failed, name)).build(),
			)
		}
	}

	fun cancel(c: Context, id: Int) {
		save(c, scheduled(c).filter { it.id != id })
		c.getSystemService(AlarmManager::class.java).cancel(alarmIntent(c, id))
	}

	/** Moves scheduled recordings when channel ids changed under them (provider renumbering). */
	fun remap(c: Context, moved: Map<String, String>) {
		val all = scheduled(c)
		val changed = all.map { if (it.channelKey in moved) it.copy(channelKey = moved.getValue(it.channelKey)) else it }
		if (changed != all) save(c, changed)
	}

	/** Drops a removed playlist's schedules and their alarms. */
	fun dropSource(c: Context, sourceId: String) {
		val prefix = "$sourceId:"
		val all = scheduled(c)
		val gone = all.filter { it.channelKey.startsWith(prefix) }
		if (gone.isEmpty()) return
		save(c, all - gone.toSet())
		gone.forEach { c.getSystemService(AlarmManager::class.java).cancel(alarmIntent(c, it.id)) }
	}

	private fun alarmIntent(c: Context, id: Int) = PendingIntent.getBroadcast(
		c, id, Intent(c, AlarmReceiver::class.java).putExtra("id", id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
	)

	class AlarmReceiver : BroadcastReceiver() {
		override fun onReceive(c: Context, intent: Intent) {
			val s = scheduled(c).firstOrNull { it.id == intent.getIntExtra("id", -1) } ?: return
			val app = App.of(c)
			// A cold process has to read the channel cache first; that is too slow for onReceive.
			// Whatever its age: downloading playlists here outlasts the few seconds in which
			// Android lets an alarm start a recording.
			val pending = goAsync()
			Thread {
				try {
					val ch = app.channel(s.channelKey) ?: run {
						kotlinx.coroutines.runBlocking { app.load(App.LIVE, false, maxAgeMs = Long.MAX_VALUE) }
						app.channel(s.channelKey)
					}
					if (ch != null) {
						// Only a recording that really started is done with; a failed one stays on
						// the Recordings screen instead of vanishing without a trace.
						if (start(c, ch, s.title, s.end, progStart = s.start)) save(c, scheduled(c).filter { it.id != s.id })
						else failed(c, s.name)
					} else failed(c, s.name)
				} catch (e: Exception) {
					// Android refused the background start (no exact-alarm exemption) or the playlist could not load.
					failed(c, s.name)
				} finally {
					pending.finish()
				}
			}.start()
		}
	}
}

class RecordService : Service() {
	private val progStarts = ConcurrentHashMap<String, Long>()
	private val jobs = ConcurrentHashMap<String, Thread>()
	/** When each running recording ends; the next programme's start can bring it forward. */
	private val ends = ConcurrentHashMap<String, Long>()
	/** Scheduled recordings waiting for the one before them to hand the stream over. */
	private val waiting = ArrayDeque<Intent>()
	private val cancelled: MutableSet<String> = ConcurrentHashMap.newKeySet()
	@Volatile private var stopping = false
	private var wake: android.os.PowerManager.WakeLock? = null

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onDestroy() {
		wake?.release()
		wake = null
		super.onDestroy()
	}

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		if (intent?.action == ACTION_STOP) {
			stopping = true
			synchronized(waiting) { waiting.clear() }
			jobs.values.forEach { it.interrupt() }
			stopSelf()
			return START_NOT_STICKY
		}
		if (intent?.action == ACTION_STOP_ONE) {
			intent.getStringExtra("key")?.let { k -> cancelled += k; jobs[k]?.interrupt() }
			if (jobs.isEmpty()) stopSelf()
			return START_NOT_STICKY
		}
		val key = intent?.getStringExtra("key") ?: return START_NOT_STICKY
		val name = intent.getStringExtra("name").orEmpty()
		ServiceCompat.startForeground(
			this, 1, notification(getString(R.string.recording_channel, name)),
			// specialUse, not dataSync: Android 15 stops dataSync after 6 hours a day, which ends an evening of recordings.
			if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
		)
		if (!waits(key, intent)) begin(key, intent)
		return START_NOT_STICKY
	}

	/**
	 * True when [intent] must not start now: its channel is already recording, or the scheduled
	 * recording before it still holds the one stream for its padding and hands over first.
	 */
	private fun waits(key: String, intent: Intent): Boolean = synchronized(waiting) {
		val start = intent.getLongExtra("progStart", 0)
		val end = intent.getLongExtra("end", 0)
		val running = if (jobs.containsKey(key)) key else jobs.keys.firstOrNull { !it.startsWith("dl:") } ?: return false
		val prefs = App.of(this).prefs
		val cut = if (start == 0L) null else Recorder.handoverAt(ends[running] ?: 0L, start, prefs.prePadMinutes * 60_000L, prefs.postPadMinutes * 60_000L)
		if (cut != null) {
			endAt(running, cut)
			waiting += intent
			return true
		}
		if (running != key) return false
		// The programmes overlap on one channel: the recording already running covers both.
		val runningEnd = ends[key] ?: 0L
		if (runningEnd != 0L && end > runningEnd) endAt(key, end)
		true
	}

	private fun endAt(key: String, end: Long) {
		ends[key] = end
		Recorder.active.computeIfPresent(key) { _, a -> a.copy(end = end) }
	}

	/** A recording is over: starts the one waiting for the stream, or ends the service. */
	private fun next() {
		val intent = synchronized(waiting) { waiting.removeFirstOrNull() }
		if (intent != null && !stopping) begin(intent.getStringExtra("key").orEmpty(), intent) else if (jobs.isEmpty()) stopSelf()
	}

	private fun begin(key: String, intent: Intent) {
		val name = intent.getStringExtra("name").orEmpty()
		// A foreground service keeps the process alive, not the CPU: without a wake lock the
		// copy loop starves once the screen is off. 12 h cap; onDestroy always releases.
		if (wake == null) {
			wake = getSystemService(android.os.PowerManager::class.java)
				.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "dev.serrebi.accessibleiptv:recorder")
				.also { it.setReferenceCounted(false); it.acquire(12 * 60 * 60 * 1000L) }
		}
		val url = intent.getStringExtra("url").orEmpty()
		val title = intent.getStringExtra("title").orEmpty()
		val end = intent.getLongExtra("end", 0)
		val progStart = intent.getLongExtra("progStart", 0)
		val expect = intent.getLongExtra("expect", 0)
		cancelled -= key
		val label = listOf(name, title).filter { it.isNotBlank() }.joinToString(" - ")
		Recorder.active[key] = Recorder.Active(key, label, if (key.startsWith("dl:")) "" else key, System.currentTimeMillis(), end)
		progStarts[key] = progStart
		ends[key] = end
		jobs[key] = Thread { record(key, name, title, url, end, expect) }.also { it.start() }
	}

	private fun record(key: String, name: String, title: String, url: String, end: Long, expect: Long) {
		val progStart = progStarts.remove(key) ?: 0L
		val label = listOf(name, title).filter { it.isNotBlank() }.joinToString(" - ")
		val real = if (!url.startsWith(Channel.STALKER_SCHEME)) url else runCatching {
			val app = App.of(this)
			app.resolveUrl(app.channel(key)!!)
		}.getOrNull()
		if (real == null) {
			// A portal link that could not be issued must not look like a recording that is running.
			Recorder.failed(this, label)
			jobs.remove(key)
			Recorder.active.remove(key)
			next()
			return
		}
		val (plain, headers) = M3uParser.splitHeaders(real)
		val download = key.startsWith("dl:")
		val hls = isHlsUrl(plain)
		// A live TS channel reads the tap, which watching may already have opened; everything
		// else — an HLS stream, a download — takes the one provider stream for itself.
		val shared = if (!download && !hls) LiveChannels.attachUrl(key, plain, headers) else null
		val gate = if (download) Streams.downloadId(plain) else if (hls) Streams.liveId(key) else null
		if ((shared == null && gate == null) || (gate != null && !Streams.acquire(gate))) {
			// Another stream is in use: a missed recording must say so, never run silently.
			Recorder.failed(this, label)
			jobs.remove(key)
			Recorder.active.remove(key)
			next()
			return
		}
		val fileName = "${label.replace(Regex("[\\\\/:*?\"<>|]"), "_")} ${Format.dateTime(System.currentTimeMillis()).replace(Regex("[\\\\/:]"), "-")}.ts"
		val values = ContentValues().apply {
			put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
			put(MediaStore.Video.Media.MIME_TYPE, "video/mp2t")
			put(MediaStore.Video.Media.RELATIVE_PATH, Recorder.FOLDER)
			put(MediaStore.Video.Media.IS_PENDING, 1)
		}
		var uri: android.net.Uri? = null
		var ok = false
		var early = false
		var failed = false
		var written = 0L
		val done = { stopping || key in cancelled || Thread.currentThread().isInterrupted || (ends[key] ?: end).let { it != 0L && System.currentTimeMillis() >= it } }
		try {
			uri = contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
			// A catch-up download that ends early is fetched again from the start, up to three times.
			for (attempt in 1..3) {
				val clock = TsClock()
				if (uri != null) contentResolver.openOutputStream(uri, "wt")?.use { raw ->
					written = 0
					val out = clock.watching(object : java.io.FilterOutputStream(raw) {
						override fun write(b: ByteArray, off: Int, len: Int) {
							out.write(b, off, len)
							written += len
						}
					})
					// The tap reconnects a live stream itself; a download (a file) ends at its end,
					// and an HLS stream is followed one request at a time.
					ok = when {
						hls -> {
							var at: String? = null
							Hls.download(open = { u -> Net.open(u, headers) { at = it.url.toString() } }, url = plain, out = out, done = done, landed = { at })
						}
						shared != null -> Recorder.copy({ shared.reader() }, out, reconnect = false, done = done)
						else -> Recorder.copy({ Net.open(plain, headers) }, out, reconnect = false, done = done)
					}
				}
				early = Recorder.endedEarly(clock.durationMs, expect)
				if (!early || done()) break
				// Python PR #55: a retry captures into a fresh entry — the playable part of
				// this attempt is published and kept, not truncated away by the next attempt
				// reopening the same entry with "wt".
				if (uri != null && written > 0) {
					runCatching { contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) }
					uri = contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
					written = 0
				}
				try { Thread.sleep(3_000) } catch (_: InterruptedException) { break }
			}
		} catch (_: InterruptedException) {
			// Stop pressed while waiting for the next piece: a finished recording, not a failed one.
			ok = written > 0
		} catch (e: Exception) {
			// Storage failed: keep what was written.
			failed = true
			android.util.Log.e("AiptvRecorder", "Recording failed", e)
		} finally {
			try {
				if (uri != null) {
					if (written > 0) contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
					else contentResolver.delete(uri, null, null)
				}
			} catch (e: Exception) {
				failed = true
				android.util.Log.e("AiptvRecorder", "Could not finalize recording", e)
			}
			// The stream is free again: watching may keep the tap, the last reader closes it.
			shared?.let { LiveChannels.leave(it) }
			gate?.let { Streams.release(it) }
			jobs.remove(key)
			Recorder.active.remove(key)
			cancelled -= key
			// A saved recording is remembered, so a series rule never schedules this airing again.
			if (!failed && ok && written > 0 && !download) {
				val startedAt = if (progStart > 0) progStart else System.currentTimeMillis()
				Recorder.noteRecorded(this, key, title, startedAt, if (end > startedAt) end else startedAt + 1)
			}
			// Python PR #54: a clean download that left no usable file is its own failure,
			// not a save — the empty file was already deleted above.
			val msg = when { failed || !ok -> R.string.recording_failed; early -> R.string.download_ended_early; download && written == 0L -> R.string.download_no_usable_file; else -> R.string.recording_saved }
			runCatching { getSystemService(NotificationManager::class.java).notify(
				key.hashCode(),
				NotificationCompat.Builder(this, Recorder.NOTIF_CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done)
					.setContentTitle(getString(msg, label)).build(),
			) }.onFailure { android.util.Log.e("AiptvRecorder", "Could not notify recording result", it) }
			next()
		}
	}

	private fun notification(text: String): Notification {
		val stop = PendingIntent.getService(this, 0, Intent(this, RecordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
		return NotificationCompat.Builder(this, Recorder.NOTIF_CHANNEL)
			.setSmallIcon(android.R.drawable.presence_video_online)
			.setContentTitle(text)
			.setOngoing(true)
			.addAction(0, getString(R.string.stop_recording), stop)
			.build()
	}

	companion object {
		const val ACTION_STOP = "stop"
		const val ACTION_STOP_ONE = "stopOne"
	}
}
