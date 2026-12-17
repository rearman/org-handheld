package com.rearman.orgpalm

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.rearman.orgpalm.org.Entry
import com.rearman.orgpalm.org.FieldChange
import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.RepeatUnit
import com.rearman.orgpalm.org.Timestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

// The alarms of PLAN.md phase 6: an entry w/ :APPT_WARNTIME: warns that many minutes ere the start of
// each timed occurrence, as org-agenda-to-appt reads it; an entry w/o it has no alarm (DESIGN.md
// section 3, Entries). Each entry keeps one exact alarm, set for its next occurrence.
object Alarms {
	private const val CHANNEL = "alarms"
	private const val PREFS = "alarms"
	private const val IDS = "ids"
	private const val SCHEDULED = "scheduled"
	private const val EXTRA_ID = "id"
	private const val EXTRA_AT_MILLIS = "at_millis"
	private const val EXTRA_TITLE = "title"
	private const val EXTRA_TEXT = "text"

	// How far ahead the next occurrence is sought. Limit: a repeat rarer than yearly, or a first date
	// further out, gets no alarm until the window reaches it; a search per repeater is the upgrade.
	const val WINDOW_DAYS = 366L

	// Safely below Android 12+'s 500-alarm per-app limit in AlarmManager.
	const val MAX_ALARMS = 450

	private val TIME = DateTimeFormatter.ofPattern("HH:mm")
	private val lock = Any()
	private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val rescheduleLock = Any()
	private var rescheduleJob: Job? = null
	private var pendingReschedule = false
	private var pendingMinNow: LocalDateTime? = null
	private var pendingCachedFirst = false
	private const val RECEIVER_TIMEOUT_MS = 8_000L

	// One alarm: its id (unique per document & heading), when it rings, when the event starts, & the
	// entry's title.
	data class Alarm(val id: Int, val at: LocalDateTime, val start: LocalDateTime, val title: String)

	// The next alarm after [now] of each entry w/ :APPT_WARNTIME:, from the timed stamps that put it
	// on the agenda (Agenda.stampOn).
	fun next(files: List<OrgFile>, now: LocalDateTime): List<Alarm> =
		nextKeyed(files.map { it.path to it }, now)

	// Same as [next], keyed by document URI so duplicate relative paths across folders never collide.
	fun nextLoaded(loaded: List<Loaded>, now: LocalDateTime): List<Alarm> =
		nextKeyed(loaded.map { it.uri.toString() to it.file }, now)

	private data class ScheduledEntry(val alarm: Alarm, val atMillis: Long)

	private fun nextKeyed(files: List<Pair<String, OrgFile>>, now: LocalDateTime): List<Alarm> {
		val out = ArrayList<Alarm>()
		val usedIds = HashSet<Int>()
		val lastDate = now.toLocalDate().plusDays(WINDOW_DAYS)
		for ((key, file) in files) {
			for (e in file.entries) {
				if (e.done || !e.inAgenda) continue
				val warn = e.property(FieldChange.WARN_TIME)?.trim()?.toIntOrNull()?.takeIf { it >= 0 } ?: continue
				val start = earliestTimedStart(e, now.plusMinutes(warn.toLong()), lastDate) ?: continue
				val at = start.minusMinutes(warn.toLong())
				var id = "$key\n${e.anchor.lineIndex}\n${e.anchor.headingLine}".hashCode()
				while (!usedIds.add(id)) id++
				out.add(Alarm(id, at, start, e.title))
			}
		}
		out.sortBy { it.at }
		return if (out.size > MAX_ALARMS) out.subList(0, MAX_ALARMS) else out
	}

	// Finds the earliest timed occurrence of [e] strictly after [minStart] on or before [lastDate],
	// inspecting only timed sources (scheduled, deadline, active stamps, same-day timed ranges).
	private fun earliestTimedStart(e: Entry, minStart: LocalDateTime, lastDate: LocalDate): LocalDateTime? {
		val minDate = minStart.toLocalDate()
		if (minDate.isAfter(lastDate)) return null
		val minTime = minStart.toLocalTime()
		var best: LocalDateTime? = null

		fun consider(ts: Timestamp, planning: Boolean, scheduled: Boolean) {
			val time = ts.start ?: return
			if (!ts.active) return
			val from = if (time.isAfter(minTime)) minDate else minDate.plusDays(1)
			val to = best?.toLocalDate()?.let { minOf(lastDate, it) } ?: lastDate
			if (from.isAfter(to)) return
			val d = firstOccurrence(ts, from, to, planning, scheduled) ?: return
			val candidate = d.atTime(time)
			if (best == null || candidate.isBefore(best)) best = candidate
		}

		e.scheduled?.let { consider(it, planning = true, scheduled = true) }
		e.deadline?.let { consider(it, planning = true, scheduled = false) }
		for (ts in e.activeStamps) consider(ts, planning = false, scheduled = false)
		for (r in e.ranges) {
			if (r.multiDay) continue
			val time = r.start.start ?: continue
			val d = r.startDate
			if (d.isBefore(minDate) || d.isAfter(lastDate)) continue
			val candidate = d.atTime(time)
			if (candidate.isAfter(minStart) && (best == null || candidate.isBefore(best))) {
				best = candidate
			}
		}
		return best
	}

	private fun firstOccurrence(ts: Timestamp, from: LocalDate, to: LocalDate, planning: Boolean, scheduled: Boolean): LocalDate? {
		if (!ts.active || to.isBefore(from)) return null
		val r = ts.repeater
		if (r == null || r.value == 0 || (!planning && ts.warning != null && !ts.warningFirst)) {
			if (scheduled && ts.warning != null) return null
			return if (!ts.date.isBefore(from) && !ts.date.isAfter(to)) ts.date else null
		}
		if (ts.date.isAfter(to)) return null
		return when (r.unit) {
			RepeatUnit.DAY, RepeatUnit.WEEK -> {
				val step = r.value.toLong() * (if (r.unit == RepeatUnit.WEEK) 7 else 1)
				val first = if (from.isAfter(ts.date)) Math.floorDiv(ChronoUnit.DAYS.between(ts.date, from) + step - 1, step) else 0L
				var d = ts.date.plusDays(first * step)
				if (scheduled && ts.warning != null && d == ts.date) d = d.plusDays(step)
				if (!d.isAfter(to)) d else null
			}
			RepeatUnit.MONTH, RepeatUnit.YEAR, RepeatUnit.HOUR -> {
				val dates = if (planning) ts.planningDates(from, to, scheduled) else ts.occurrences(from, to)
				dates.firstOrNull()
			}
		}
	}

	// Cancels changed/obsolete alarms & schedules [loaded], serialized across walk & receivers.
	fun schedule(context: Context, loaded: List<Loaded>, minNow: LocalDateTime = LocalDateTime.now()) {
		scheduleAlarms(context, nextLoaded(loaded, minNow))
	}

	// Re-registers previously persisted future alarms synchronously (fast path for reboot/time change).
	fun rescheduleCached(context: Context, now: LocalDateTime = LocalDateTime.now()) {
		synchronized(lock) {
			val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
			val raw = prefs.getString(SCHEDULED, null) ?: return
			val cached = decode(raw).filter { it.at.isAfter(now) }
			applyScheduleLocked(context, cached, force = true)
		}
	}

	private fun scheduleAlarms(context: Context, alarms: List<Alarm>) {
		synchronized(lock) {
			applyScheduleLocked(context, alarms, force = false)
		}
	}

	private fun sameSchedule(a: ScheduledEntry, b: ScheduledEntry): Boolean =
		a.atMillis == b.atMillis && a.alarm.start == b.alarm.start && a.alarm.title == b.alarm.title

	private fun applyScheduleLocked(context: Context, alarms: List<Alarm>, force: Boolean) {
		val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
		val zone = ZoneId.systemDefault()
		val newEntries = alarms.map { a -> ScheduledEntry(a, a.at.atZone(zone).toInstant().toEpochMilli()) }
		val encoded = encode(zone.id, newEntries)
		val prevRaw = prefs.getString(SCHEDULED, null)
		if (!force && encoded == prevRaw) return
		val am = context.getSystemService(AlarmManager::class.java) ?: return

		val oldIdSet = prefs.getStringSet(IDS, emptySet()).orEmpty()
		val prevById: Map<Int, ScheduledEntry> = if (!force && prevRaw != null) {
			decodeEntries(prevRaw).associateBy { it.alarm.id }
		} else {
			emptyMap()
		}
		val newById = newEntries.associateBy { it.alarm.id }

		for (rawId in oldIdSet) {
			val oldId = rawId.toIntOrNull() ?: continue
			val next = newById[oldId]
			val prev = prevById[oldId]
			if (force || next == null || prev == null || !sameSchedule(prev, next)) {
				cancelPending(context, am, oldId)
			}
		}

		val scheduledIds = HashSet<String>(newEntries.size)
		val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
		for (entry in newEntries) {
			val a = entry.alarm
			val idStr = a.id.toString()
			val prev = prevById[a.id]
			if (!force && prev != null && sameSchedule(prev, entry) && idStr in oldIdSet) {
				scheduledIds.add(idStr)
				continue
			}
			val pi = pending(context, a.id, a, entry.atMillis)
			// W/o the exact-alarm grant (API 31 & up), the alarm rings inexactly rather than not at all.
			runCatching {
				if (canExact) {
					am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, entry.atMillis, pi)
				} else {
					am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, entry.atMillis, pi)
				}
				scheduledIds.add(idStr)
			}
		}
		prefs.edit()
			.putStringSet(IDS, scheduledIds)
			.putString(SCHEDULED, encoded)
			.commit()
	}

	private fun cancelPending(context: Context, am: AlarmManager, id: Int) {
		val intent = Intent(context, AlarmReceiver::class.java)
		val pi = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
		if (pi != null) {
			am.cancel(pi)
			pi.cancel()
		}
	}

	// Reads the folders fresh & schedules, isolating per-folder & per-file errors.
	suspend fun scheduleFromDisk(context: Context, minNow: LocalDateTime = LocalDateTime.now()) {
		val stores = Stores(context)
		val storage = Storage(context.contentResolver)
		val settings = stores.settings.first()
		val loaded = ArrayList<Loaded>()
		val seenDocKeys = HashSet<String>()
		for (folder in stores.folders.first()) {
			val files = try {
				storage.orgFiles(folder)
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				continue
			}
			val authority = Uri.parse(folder.uri).authority ?: ""
			for ((uri, found) in files) {
				if (!seenDocKeys.add("$authority:${found.id}")) continue
				try {
					loaded.add(Loaded(uri, OrgFile.parse(found.path, storage.read(uri), settings)))
				} catch (e: CancellationException) {
					throw e
				} catch (_: Exception) {
					// Skip unreadable file; keep scheduling healthy ones.
				}
			}
		}
		schedule(context, loaded, minNow)
	}

	private fun pending(context: Context, id: Int, alarm: Alarm?, atMillis: Long): PendingIntent {
		val intent = Intent(context, AlarmReceiver::class.java)
		alarm?.let {
			intent.putExtra(EXTRA_ID, it.id)
			intent.putExtra(EXTRA_AT_MILLIS, atMillis)
			intent.putExtra(EXTRA_TITLE, it.title)
			intent.putExtra(EXTRA_TEXT, "At ${TIME.format(it.start)}")
		}
		return PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
	}

	fun post(context: Context, intent: Intent) {
		val nm = context.getSystemService(NotificationManager::class.java) ?: return
		nm.createNotificationChannel(NotificationChannel(CHANNEL, "Alarms", NotificationManager.IMPORTANCE_HIGH))
		val launch = Intent(context, MainActivity::class.java).apply {
			flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
		}
		val open = PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
		val title = intent.getStringExtra(EXTRA_TITLE) ?: return
		val id = intent.getIntExtra(EXTRA_ID, title.hashCode())
		val n = Notification.Builder(context, CHANNEL)
			.setSmallIcon(android.R.drawable.ic_popup_reminder)
			.setContentTitle(title)
			.setContentText(intent.getStringExtra(EXTRA_TEXT))
			.setContentIntent(open)
			.setAutoCancel(true)
			.build()
		nm.notify(id, n)
	}

	// Advances [now] past a just-fired alarm's scheduled time so slight early delivery cannot re-fire it.
	internal fun minNowAfterFire(intent: Intent, now: LocalDateTime = LocalDateTime.now()): LocalDateTime {
		val atMillis = intent.getLongExtra(EXTRA_AT_MILLIS, 0L)
		if (atMillis <= 0L) return now
		val fired = Instant.ofEpochMilli(atMillis).atZone(ZoneId.systemDefault()).toLocalDateTime().plusSeconds(1)
		return if (fired.isAfter(now)) fired else now
	}

	// Runs [Alarms.scheduleFromDisk] (and optionally [rescheduleCached] first) off the main thread for
	// the length of a receiver's goAsync, coalescing concurrent broadcasts so two SAF walks never run
	// simultaneously and always finishing within Android's BroadcastReceiver timeout.
	fun rescheduleAsync(
		receiver: BroadcastReceiver,
		context: Context,
		minNow: LocalDateTime = LocalDateTime.now(),
		cachedFirst: Boolean = false,
	) {
		val appContext = context.applicationContext
		val result = receiver.goAsync()
		val job = synchronized(rescheduleLock) {
			val prev = pendingMinNow
			pendingMinNow = if (prev == null || minNow.isAfter(prev)) minNow else prev
			pendingCachedFirst = pendingCachedFirst || cachedFirst
			pendingReschedule = true
			val current = rescheduleJob
			if (current == null || !current.isActive) {
				receiverScope.launch { drainReschedules(appContext) }.also { rescheduleJob = it }
			} else {
				current
			}
		}
		receiverScope.launch {
			try {
				withTimeoutOrNull(RECEIVER_TIMEOUT_MS) { job.join() }
			} finally {
				result.finish()
			}
		}
	}

	private suspend fun drainReschedules(appContext: Context) {
		while (true) {
			val (minNow, cachedFirst) = synchronized(rescheduleLock) {
				if (!pendingReschedule) {
					rescheduleJob = null
					return
				}
				pendingReschedule = false
				val m = pendingMinNow ?: LocalDateTime.now()
				val c = pendingCachedFirst
				pendingMinNow = null
				pendingCachedFirst = false
				m to c
			}
			try {
				withTimeoutOrNull(RECEIVER_TIMEOUT_MS) {
					if (cachedFirst) rescheduleCached(appContext, minNow)
					scheduleFromDisk(appContext, minNow)
				}
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				// A folder w/o permission or a file gone: the next walk in the app schedules again.
			}
		}
	}

	private fun encode(zoneId: String, entries: List<ScheduledEntry>): String = JSONObject()
		.put("zone", zoneId)
		.put(
			"alarms",
			JSONArray(
				entries.map { e ->
					val a = e.alarm
					JSONObject()
						.put("id", a.id)
						.put("atMillis", e.atMillis)
						.put("at", a.at.toString())
						.put("start", a.start.toString())
						.put("title", a.title)
				},
			),
		)
		.toString()

	private fun decodeEntries(raw: String): List<ScheduledEntry> = runCatching {
		val trimmed = raw.trimStart()
		if (!trimmed.startsWith("{")) return@runCatching emptyList()
		val obj = JSONObject(trimmed)
		val arr = obj.optJSONArray("alarms") ?: return@runCatching emptyList()
		(0 until arr.length()).mapNotNull { i ->
			runCatching {
				val o = arr.getJSONObject(i)
				if (!o.has("atMillis")) return@mapNotNull null
				ScheduledEntry(
					alarm = Alarm(
						id = o.getInt("id"),
						at = LocalDateTime.parse(o.getString("at")),
						start = LocalDateTime.parse(o.getString("start")),
						title = o.getString("title"),
					),
					atMillis = o.getLong("atMillis"),
				)
			}.getOrNull()
		}
	}.getOrDefault(emptyList())

	private fun decode(raw: String): List<Alarm> = runCatching {
		val trimmed = raw.trimStart()
		val arr = if (trimmed.startsWith("{")) {
			JSONObject(trimmed).optJSONArray("alarms") ?: return@runCatching emptyList()
		} else {
			JSONArray(trimmed)
		}
		(0 until arr.length()).mapNotNull { i ->
			runCatching {
				val o = arr.getJSONObject(i)
				Alarm(
					id = o.getInt("id"),
					at = LocalDateTime.parse(o.getString("at")),
					start = LocalDateTime.parse(o.getString("start")),
					title = o.getString("title"),
				)
			}.getOrNull()
		}
	}.getOrDefault(emptyList())
}

// Posts an alarm, then sets the entry's next one.
class AlarmReceiver : BroadcastReceiver() {
	override fun onReceive(context: Context, intent: Intent) {
		Alarms.post(context, intent)
		Alarms.rescheduleAsync(this, context, Alarms.minNowAfterFire(intent))
	}
}

// Sets the alarms & refreshes home-screen widgets after a reboot, app update, time/timezone change, or exact-alarm grant.
class BootReceiver : BroadcastReceiver() {
	override fun onReceive(context: Context, intent: Intent) {
		when (intent.action) {
			Intent.ACTION_BOOT_COMPLETED,
			Intent.ACTION_MY_PACKAGE_REPLACED,
			Intent.ACTION_TIMEZONE_CHANGED,
			Intent.ACTION_TIME_CHANGED,
			AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
			-> {
				Alarms.rescheduleAsync(this, context, cachedFirst = true)
				Widgets.refreshAllAsync(context, forceDisk = true)
			}
		}
	}
}
