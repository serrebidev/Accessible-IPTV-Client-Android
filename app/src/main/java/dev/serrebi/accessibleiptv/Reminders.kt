package dev.serrebi.accessibleiptv

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Programme reminders, like the desktop's: a notification [LEAD_MINUTES] before a programme
 * starts. Kept in their own prefs file (not exported with settings) and re-armed after a reboot.
 */
object Reminders {
	const val LEAD_MINUTES = 5
	/** Desktop MAX_REMINDERS. */
	const val MAX = 500
	private const val NOTIF_CHANNEL = "reminders"

	data class Reminder(val channelKey: String, val channelName: String, val title: String, val start: Long, val stop: Long) {
		/** One reminder per programme: the same channel and start is the same programme. */
		val id: Int get() = "$channelKey@$start".hashCode()
		val notifyAt: Long get() = start - LEAD_MINUTES * 60_000L

		fun toJson(): JSONObject = JSONObject().put("k", channelKey).put("c", channelName).put("t", title).put("s", start).put("e", stop)

		companion object {
			fun fromJson(o: JSONObject) = Reminder(o.getString("k"), o.optString("c"), o.optString("t"), o.getLong("s"), o.getLong("e"))
		}
	}

	private fun sp(c: Context) = c.getSharedPreferences("reminders", Context.MODE_PRIVATE)

	/** Reminders whose programme has not ended, soonest first. */
	fun all(c: Context, now: Long = System.currentTimeMillis()): List<Reminder> = parse(sp(c).getString("list", "[]")!!, now)

	/** A damaged entry is skipped, never a reason to lose the others. */
	internal fun parse(json: String, now: Long): List<Reminder> {
		val a = runCatching { JSONArray(json) }.getOrElse { JSONArray() }
		return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { runCatching { Reminder.fromJson(it) }.getOrNull() } }
			.filter { it.stop > now && it.stop > it.start }.sortedBy { it.start }
	}

	private fun save(c: Context, list: List<Reminder>) = sp(c).edit { putString("list", JSONArray(list.map { it.toJson() }).toString()) }

	fun has(c: Context, channelKey: String, start: Long) = all(c).any { it.channelKey == channelKey && it.start == start }

	/** Adds a reminder for a programme that has not started; false when it cannot be added. */
	@Synchronized fun add(c: Context, p: Programme, channel: Channel): Boolean {
		val r = Reminder(channel.key, channel.name, p.title, p.start, p.stop)
		val list = all(c)
		if (r.start <= System.currentTimeMillis() || list.size >= MAX) return false
		if (list.none { it.id == r.id }) save(c, list + r)
		arm(c, r)
		return true
	}

	@Synchronized fun cancel(c: Context, r: Reminder) {
		save(c, all(c).filter { it.id != r.id })
		c.getSystemService(AlarmManager::class.java).cancel(intent(c, r.id))
	}

	/** Moves reminders when channel ids changed under them; the alarm id is made from the key. */
	@Synchronized fun remap(c: Context, moved: Map<String, String>) {
		val list = all(c)
		val changed = list.filter { it.channelKey in moved }
		if (changed.isEmpty()) return
		save(c, list.map { if (it.channelKey in moved) it.copy(channelKey = moved.getValue(it.channelKey)) else it }.distinctBy { it.id })
		changed.forEach { c.getSystemService(AlarmManager::class.java).cancel(intent(c, it.id)) }
		rearm(c)
	}

	private fun arm(c: Context, r: Reminder) {
		val am = c.getSystemService(AlarmManager::class.java)
		val at = maxOf(System.currentTimeMillis() + 1_000, r.notifyAt)
		if (Recorder.canScheduleExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(c, r.id))
		else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(c, r.id))
	}

	/** Alarms do not survive a reboot; [Recorder.BootReceiver] calls this to put them back. */
	fun rearm(c: Context) = all(c).filter { it.start > System.currentTimeMillis() }.forEach { arm(c, it) }

	private fun intent(c: Context, id: Int) = PendingIntent.getBroadcast(
		c, id, Intent(c, AlarmReceiver::class.java).putExtra("id", id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
	)

	class AlarmReceiver : BroadcastReceiver() {
		override fun onReceive(c: Context, intent: Intent) {
			val r = all(c).firstOrNull { it.id == intent.getIntExtra("id", 0) } ?: return
			val nm = c.getSystemService(NotificationManager::class.java)
			nm.createNotificationChannel(NotificationChannel(NOTIF_CHANNEL, c.getString(R.string.reminders), NotificationManager.IMPORTANCE_HIGH))
			val open = PendingIntent.getActivity(
				c, r.id, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
				PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
			)
			runCatching {
				nm.notify(
					r.id,
					NotificationCompat.Builder(c, NOTIF_CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
						.setContentTitle(r.title)
						.setContentText(c.getString(R.string.reminder_text, r.channelName, Format.time(r.start)))
						.setCategory(NotificationCompat.CATEGORY_REMINDER)
						.setPriority(NotificationCompat.PRIORITY_HIGH)
						.setContentIntent(open).setAutoCancel(true).build(),
				)
			}
		}
	}
}
