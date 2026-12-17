package com.rearman.orgpalm

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.activity.ComponentActivity
import com.rearman.orgpalm.org.OrgFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate

// Deep-link actions launched from the home-screen shortcut & timeline widget into MainActivity.
sealed interface AppAction {
	data object Capture : AppAction
	data class OpenTimeline(val level: Level, val date: LocalDate) : AppAction
	data class OpenEntry(
		val level: Level,
		val date: LocalDate,
		val uri: String,
		val lineIndex: Int,
		val headingLine: String,
	) : AppAction
}

object WidgetActions {
	const val ACTION_CAPTURE = "com.rearman.orgpalm.action.WIDGET_CAPTURE"
	const val ACTION_OPEN_TIMELINE = "com.rearman.orgpalm.action.WIDGET_OPEN_TIMELINE"
	const val ACTION_OPEN_ENTRY = "com.rearman.orgpalm.action.WIDGET_OPEN_ENTRY"

	const val EXTRA_LEVEL = "widget_level"
	const val EXTRA_DATE = "widget_date"
	const val EXTRA_URI = "widget_uri"
	const val EXTRA_LINE = "widget_line"
	const val EXTRA_HEADING = "widget_heading"

	fun captureIntent(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
		action = ACTION_CAPTURE
		flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
	}

	fun openTimelineIntent(context: Context, level: Level, date: LocalDate): Intent = Intent(context, MainActivity::class.java).apply {
		action = ACTION_OPEN_TIMELINE
		data = Uri.parse("orgpalm://timeline/${level.name}/$date")
		putExtra(EXTRA_LEVEL, level.name)
		putExtra(EXTRA_DATE, date.toString())
		flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
	}

	fun openEntryIntent(context: Context, item: WidgetListItem.EntryRow): Intent = Intent(context, MainActivity::class.java).apply {
		action = ACTION_OPEN_ENTRY
		data = Uri.parse("orgpalm://entry/${item.level.name}/${item.date}/${item.lineIndex}/${item.uri.hashCode()}")
		putExtra(EXTRA_LEVEL, item.level.name)
		putExtra(EXTRA_DATE, item.date.toString())
		putExtra(EXTRA_URI, item.uri)
		putExtra(EXTRA_LINE, item.lineIndex)
		putExtra(EXTRA_HEADING, item.headingLine)
		flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
	}

	fun openTimelineFillIn(level: Level, date: LocalDate): Intent = Intent().apply {
		action = ACTION_OPEN_TIMELINE
		putExtra(EXTRA_LEVEL, level.name)
		putExtra(EXTRA_DATE, date.toString())
	}

	fun openEntryFillIn(item: WidgetListItem.EntryRow): Intent = Intent().apply {
		action = ACTION_OPEN_ENTRY
		putExtra(EXTRA_LEVEL, item.level.name)
		putExtra(EXTRA_DATE, item.date.toString())
		putExtra(EXTRA_URI, item.uri)
		putExtra(EXTRA_LINE, item.lineIndex)
		putExtra(EXTRA_HEADING, item.headingLine)
	}

	fun parse(intent: Intent?): AppAction? {
		if (intent == null) return null
		return when (intent.action) {
			ACTION_CAPTURE -> AppAction.Capture
			ACTION_OPEN_TIMELINE -> {
				val level = WidgetModel.parseLevel(intent.getStringExtra(EXTRA_LEVEL))
				val date = intent.getStringExtra(EXTRA_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
				AppAction.OpenTimeline(level, date)
			}
			ACTION_OPEN_ENTRY -> {
				val level = WidgetModel.parseLevel(intent.getStringExtra(EXTRA_LEVEL))
				val date = intent.getStringExtra(EXTRA_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
				val uri = intent.getStringExtra(EXTRA_URI) ?: return AppAction.OpenTimeline(level, date)
				val line = intent.getIntExtra(EXTRA_LINE, -1)
				val heading = intent.getStringExtra(EXTRA_HEADING) ?: ""
				if (line < 0) AppAction.OpenTimeline(level, date) else AppAction.OpenEntry(level, date, uri, line, heading)
			}
			else -> null
		}
	}
}

private data class WidgetPalette(
	val surfaceLow: Int,
	val surfaceHigh: Int,
	val onPrimary: Int,
	val onPrimaryContainer: Int,
	val onSecondaryContainer: Int,
	val onSurface: Int,
	val onSurfaceVariant: Int,
	val outline: Int,
	val bgRounded: Int,
	val segLeading: Int,
	val segMiddle: Int,
	val segTrailing: Int,
	val segSelected: Int,
	val todayPillBg: Int,
	val barBg: Int,
	val timedBlockBg: Int,
) {
	companion object {
		suspend fun of(context: Context): WidgetPalette {
			val theme = runCatching { Stores(context).theme.first() }.getOrDefault(Theme.SYSTEM)
			val dark = when (theme) {
				Theme.SYSTEM -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
				Theme.LIGHT -> false
				Theme.DARK -> true
			}
			return if (dark) {
				WidgetPalette(
					surfaceLow = context.getColor(R.color.widget_surface_low_dark),
					surfaceHigh = context.getColor(R.color.widget_surface_high_dark),
					onPrimary = context.getColor(R.color.widget_on_primary_dark),
					onPrimaryContainer = context.getColor(R.color.widget_on_primary_container_dark),
					onSecondaryContainer = context.getColor(R.color.widget_on_secondary_container_dark),
					onSurface = context.getColor(R.color.widget_on_surface_dark),
					onSurfaceVariant = context.getColor(R.color.widget_on_surface_variant_dark),
					outline = context.getColor(R.color.widget_outline_dark),
					bgRounded = R.drawable.widget_bg_rounded_dark,
					segLeading = R.drawable.widget_seg_leading_dark,
					segMiddle = R.drawable.widget_seg_middle_dark,
					segTrailing = R.drawable.widget_seg_trailing_dark,
					segSelected = R.drawable.widget_seg_selected_dark,
					todayPillBg = R.drawable.widget_today_pill_bg_dark,
					barBg = R.drawable.widget_bar_bg_dark,
					timedBlockBg = R.drawable.widget_timed_block_bg_dark,
				)
			} else {
				WidgetPalette(
					surfaceLow = context.getColor(R.color.widget_surface_low_light),
					surfaceHigh = context.getColor(R.color.widget_surface_high_light),
					onPrimary = context.getColor(R.color.widget_on_primary_light),
					onPrimaryContainer = context.getColor(R.color.widget_on_primary_container_light),
					onSecondaryContainer = context.getColor(R.color.widget_on_secondary_container_light),
					onSurface = context.getColor(R.color.widget_on_surface_light),
					onSurfaceVariant = context.getColor(R.color.widget_on_surface_variant_light),
					outline = context.getColor(R.color.widget_outline_light),
					bgRounded = R.drawable.widget_bg_rounded_light,
					segLeading = R.drawable.widget_seg_leading_light,
					segMiddle = R.drawable.widget_seg_middle_light,
					segTrailing = R.drawable.widget_seg_trailing_light,
					segSelected = R.drawable.widget_seg_selected_light,
					todayPillBg = R.drawable.widget_today_pill_bg_light,
					barBg = R.drawable.widget_bar_bg_light,
					timedBlockBg = R.drawable.widget_timed_block_bg_light,
				)
			}
		}
	}
}

object Widgets {
	private const val PREFS = "widgets"
	private const val KEY_MODE = "mode_"
	private const val KEY_OFFSET = "offset_"

	internal const val ACTION_SET_MODE = "com.rearman.orgpalm.widget.SET_MODE"
	internal const val ACTION_STEP = "com.rearman.orgpalm.widget.STEP"
	internal const val EXTRA_DELTA = "delta"

	private const val RECEIVER_TIMEOUT_MS = 8_000L
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

	private val WEEK_HDR_IDS = intArrayOf(
		R.id.widget_week_hdr_0,
		R.id.widget_week_hdr_1,
		R.id.widget_week_hdr_2,
		R.id.widget_week_hdr_3,
		R.id.widget_week_hdr_4,
		R.id.widget_week_hdr_5,
		R.id.widget_week_hdr_6,
	)

	private val WEEK_COL_IDS = intArrayOf(
		R.id.widget_week_col_0,
		R.id.widget_week_col_1,
		R.id.widget_week_col_2,
		R.id.widget_week_col_3,
		R.id.widget_week_col_4,
		R.id.widget_week_col_5,
		R.id.widget_week_col_6,
	)

	private val MONTH_DOW_IDS = intArrayOf(
		R.id.widget_month_dow_0,
		R.id.widget_month_dow_1,
		R.id.widget_month_dow_2,
		R.id.widget_month_dow_3,
		R.id.widget_month_dow_4,
		R.id.widget_month_dow_5,
		R.id.widget_month_dow_6,
	)

	private val MONTH_DIV_IDS = intArrayOf(
		R.id.widget_month_div_0,
		R.id.widget_month_div_1,
		R.id.widget_month_div_2,
		R.id.widget_month_div_3,
		R.id.widget_month_div_4,
		R.id.widget_month_div_5,
	)

	private val MONTH_ROW_IDS = intArrayOf(
		R.id.widget_month_week_0,
		R.id.widget_month_week_1,
		R.id.widget_month_week_2,
		R.id.widget_month_week_3,
		R.id.widget_month_week_4,
		R.id.widget_month_week_5,
	)

	private val MONTH_CELL_BAR_IDS = intArrayOf(
		R.id.widget_cell_bar_0,
		R.id.widget_cell_bar_1,
		R.id.widget_cell_bar_2,
	)

	@Volatile
	private var cachedFiles: List<Pair<String, OrgFile>>? = null

	fun getLevel(context: Context, appWidgetId: Int): Level {
		val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
		return WidgetModel.parseLevel(prefs.getString(KEY_MODE + appWidgetId, null))
	}

	fun setLevel(context: Context, appWidgetId: Int, level: Level) {
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
			.putString(KEY_MODE + appWidgetId, level.name)
			.putInt(KEY_OFFSET + appWidgetId, 0)
			.commit()
	}

	fun getOffset(context: Context, appWidgetId: Int): Int =
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_OFFSET + appWidgetId, 0)

	fun stepOffset(context: Context, appWidgetId: Int, delta: Int) {
		val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
		val next = prefs.getInt(KEY_OFFSET + appWidgetId, 0) + delta
		prefs.edit()
			.putInt(KEY_OFFSET + appWidgetId, next)
			.commit()
	}

	fun clear(context: Context, appWidgetIds: IntArray) {
		val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
		for (id in appWidgetIds) {
			editor.remove(KEY_MODE + id)
			editor.remove(KEY_OFFSET + id)
		}
		editor.apply()
	}

	// Pushes already-parsed files from AppModel and refreshes all timeline widgets without extra SAF I/O.
	fun onFilesUpdated(context: Context, loaded: List<Loaded>) {
		val appContext = context.applicationContext
		cachedFiles = loaded.map { it.uri.toString() to it.file }
		scope.launch {
			refreshAll(appContext, forceDisk = false)
		}
	}

	fun refreshAllAsync(context: Context, forceDisk: Boolean = true) {
		val appContext = context.applicationContext
		scope.launch {
			refreshAll(appContext, forceDisk)
		}
	}

	suspend fun refreshAll(context: Context, forceDisk: Boolean = true) {
		val manager = AppWidgetManager.getInstance(context)
		val ids = manager.getAppWidgetIds(ComponentName(context, TimelineWidgetProvider::class.java))
		if (ids.isEmpty()) return
		if (forceDisk) loadFiles(context, forceDisk = true)
		for (id in ids) {
			updateTimeline(context, manager, id, forceDisk = false, notifyList = true, scrollToStart = false)
		}
	}

	internal suspend fun loadFiles(context: Context, forceDisk: Boolean): List<Pair<String, OrgFile>> {
		if (!forceDisk) {
			cachedFiles?.let { return it }
		}
		val stores = Stores(context)
		val storage = Storage(context.contentResolver)
		val settings = stores.settings.first()
		val out = ArrayList<Pair<String, OrgFile>>()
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
					val parsed = OrgFile.parse(found.path, storage.read(uri), settings).also { it.entries }
					out.add(uri.toString() to parsed)
				} catch (e: CancellationException) {
					throw e
				} catch (_: Exception) {
					// Skip unreadable file; keep rendering healthy ones.
				}
			}
		}
		cachedFiles = out
		return out
	}

	internal fun runAsync(receiver: android.content.BroadcastReceiver, block: suspend () -> Unit) {
		val pending = receiver.goAsync()
		scope.launch {
			try {
				withTimeoutOrNull(RECEIVER_TIMEOUT_MS) { block() }
			} finally {
				pending.finish()
			}
		}
	}

	internal suspend fun updateTimeline(
		context: Context,
		manager: AppWidgetManager,
		appWidgetId: Int,
		forceDisk: Boolean,
		notifyList: Boolean,
		scrollToStart: Boolean,
	) {
		val level = getLevel(context, appWidgetId)
		val offset = getOffset(context, appWidgetId)
		val today = LocalDate.now()
		val focus = WidgetModel.focusDate(level, today, offset)
		val palette = WidgetPalette.of(context)

		val rv = RemoteViews(context.packageName, R.layout.widget_timeline)
		rv.setInt(R.id.widget_timeline_root, "setBackgroundResource", palette.bgRounded)
		rv.setTextViewText(R.id.widget_title, WidgetModel.headerTitle(level, focus))
		rv.setTextColor(R.id.widget_title, palette.onSurface)
		rv.setInt(R.id.widget_prev, "setColorFilter", palette.onSurface)
		rv.setInt(R.id.widget_next, "setColorFilter", palette.onSurface)

		val titlePi = PendingIntent.getActivity(
			context,
			appWidgetId * 1000 + 1,
			WidgetActions.openTimelineIntent(context, level, focus),
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
		)
		rv.setOnClickPendingIntent(R.id.widget_title, titlePi)
		rv.setOnClickPendingIntent(R.id.widget_prev, stepPendingIntent(context, appWidgetId, -1))
		rv.setOnClickPendingIntent(R.id.widget_next, stepPendingIntent(context, appWidgetId, 1))

		bindOption(context, rv, appWidgetId, R.id.widget_option_day, Level.DAY, level == Level.DAY, palette.segLeading, palette)
		bindOption(context, rv, appWidgetId, R.id.widget_option_week, Level.WEEK, level == Level.WEEK, palette.segMiddle, palette)
		bindOption(context, rv, appWidgetId, R.id.widget_option_month, Level.MONTH, level == Level.MONTH, palette.segTrailing, palette)

		val options = manager.getAppWidgetOptions(appWidgetId)
		val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180)
		val files = loadFiles(context, forceDisk)

		if (level == Level.MONTH) {
			rv.setViewVisibility(R.id.widget_calendar_view, View.GONE)
			rv.setViewVisibility(R.id.widget_month_grid, View.VISIBLE)
			val weeks = WidgetModel.monthWeeks(files, focus, today)
			val barSlots = when {
				minH < 170 -> 1
				minH < 240 -> 2
				else -> 3
			}
			bindMonthGrid(context, rv, appWidgetId, weeks, barSlots, palette)
			manager.updateAppWidget(appWidgetId, rv)
		} else {
			rv.setViewVisibility(R.id.widget_month_grid, View.GONE)
			rv.setViewVisibility(R.id.widget_calendar_view, View.VISIBLE)
			rv.setInt(R.id.widget_cal_divider, "setBackgroundColor", palette.outline)

			if (level == Level.DAY) {
				rv.setViewVisibility(R.id.widget_week_headers, View.GONE)
				rv.setViewVisibility(R.id.widget_week_untimed, View.GONE)
				bindDayUntimed(context, rv, appWidgetId, WidgetModel.dayUntimed(files, focus, today), titlePi, palette)
			} else {
				rv.setViewVisibility(R.id.widget_day_untimed, View.GONE)
				rv.setViewVisibility(R.id.widget_week_headers, View.VISIBLE)
				bindWeekBand(context, rv, appWidgetId, WidgetModel.weekDays(files, focus, today), palette)
			}

			val serviceIntent = Intent(context, TimelineWidgetService::class.java).apply {
				putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
				data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
			}
			@Suppress("DEPRECATION")
			rv.setRemoteAdapter(R.id.widget_list, serviceIntent)

			val templateIntent = Intent(context, MainActivity::class.java).apply {
				flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
			}
			val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
			val templatePi = PendingIntent.getActivity(
				context,
				appWidgetId * 1000 + 2,
				templateIntent,
				PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
			)
			rv.setPendingIntentTemplate(R.id.widget_list, templatePi)
			if (scrollToStart) {
				rv.setScrollPosition(R.id.widget_list, WidgetModel.FIRST_HOUR)
			}
			manager.updateAppWidget(appWidgetId, rv)
			if (notifyList) {
				manager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.widget_list)
			}
		}
	}

	private fun bindOption(
		context: Context,
		rv: RemoteViews,
		appWidgetId: Int,
		viewId: Int,
		option: Level,
		selected: Boolean,
		unselectedBg: Int,
		palette: WidgetPalette,
	) {
		rv.setTextViewText(viewId, option.label)
		rv.setInt(viewId, "setBackgroundResource", if (selected) palette.segSelected else unselectedBg)
		rv.setTextColor(viewId, if (selected) palette.onPrimary else palette.onSurface)
		val intent = Intent(context, TimelineWidgetProvider::class.java).apply {
			action = ACTION_SET_MODE
			data = Uri.parse("orgpalm://widget/$appWidgetId/mode/${option.name}")
			putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
			putExtra(WidgetActions.EXTRA_LEVEL, option.name)
		}
		val pi = PendingIntent.getBroadcast(
			context,
			appWidgetId * 1000 + 10 + option.ordinal,
			intent,
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
		)
		rv.setOnClickPendingIntent(viewId, pi)
	}

	private fun bindDayUntimed(
		context: Context,
		rv: RemoteViews,
		appWidgetId: Int,
		untimed: List<WidgetListItem.EntryRow>,
		dayPi: PendingIntent,
		palette: WidgetPalette,
	) {
		rv.removeAllViews(R.id.widget_day_untimed)
		if (untimed.isEmpty()) {
			rv.setViewVisibility(R.id.widget_day_untimed, View.GONE)
			return
		}
		rv.setViewVisibility(R.id.widget_day_untimed, View.VISIBLE)
		val maxShown = 3
		val shown = if (untimed.size > maxShown) maxShown - 1 else untimed.size
		for (i in 0 until shown) {
			val item = untimed[i]
			val pill = RemoteViews(context.packageName, R.layout.widget_week_event)
			pill.setTextViewText(R.id.widget_week_event_text, item.title)
			pill.setInt(R.id.widget_week_event_text, "setBackgroundResource", palette.barBg)
			pill.setTextColor(R.id.widget_week_event_text, palette.onSecondaryContainer)
			val pi = PendingIntent.getActivity(
				context,
				appWidgetId * 1000 + 100 + i,
				WidgetActions.openEntryIntent(context, item),
				PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
			)
			pill.setOnClickPendingIntent(R.id.widget_week_event_text, pi)
			rv.addView(R.id.widget_day_untimed, pill)
		}
		val hidden = untimed.size - shown
		if (hidden > 0) {
			val more = RemoteViews(context.packageName, R.layout.widget_week_event)
			more.setTextViewText(R.id.widget_week_event_text, "+$hidden")
			more.setInt(R.id.widget_week_event_text, "setBackgroundResource", 0)
			more.setTextColor(R.id.widget_week_event_text, palette.onSurfaceVariant)
			more.setOnClickPendingIntent(R.id.widget_week_event_text, dayPi)
			rv.addView(R.id.widget_day_untimed, more)
		}
	}

	private fun bindWeekBand(
		context: Context,
		rv: RemoteViews,
		appWidgetId: Int,
		days: List<WidgetWeekDay>,
		palette: WidgetPalette,
	) {
		val anyUntimed = days.any { it.untimed.isNotEmpty() }
		rv.setViewVisibility(R.id.widget_week_untimed, if (anyUntimed) View.VISIBLE else View.GONE)
		var slot = 0
		for (i in WEEK_HDR_IDS.indices) {
			val hdrId = WEEK_HDR_IDS[i]
			val colId = WEEK_COL_IDS[i]
			rv.removeAllViews(colId)
			val day = days.getOrNull(i) ?: continue
			rv.setTextViewText(hdrId, day.label)
			rv.setInt(hdrId, "setBackgroundResource", if (day.isToday) palette.todayPillBg else 0)
			rv.setTextColor(hdrId, if (day.isToday) palette.onPrimary else palette.onSurface)

			val dayPi = PendingIntent.getActivity(
				context,
				appWidgetId * 1000 + 20 + i,
				WidgetActions.openTimelineIntent(context, Level.DAY, day.date),
				PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
			)
			rv.setOnClickPendingIntent(hdrId, dayPi)

			if (anyUntimed) {
				rv.setInt(colId, "setBackgroundColor", if (day.isToday) palette.surfaceHigh else Color.TRANSPARENT)
				val maxShown = 2
				val shown = if (day.untimed.size > maxShown) maxShown - 1 else day.untimed.size
				for (j in 0 until shown) {
					val item = day.untimed[j]
					val pill = RemoteViews(context.packageName, R.layout.widget_week_event)
					pill.setTextViewText(R.id.widget_week_event_text, item.title)
					pill.setInt(R.id.widget_week_event_text, "setBackgroundResource", palette.barBg)
					pill.setTextColor(R.id.widget_week_event_text, palette.onSecondaryContainer)
					val pi = PendingIntent.getActivity(
						context,
						appWidgetId * 1000 + 100 + slot,
						WidgetActions.openEntryIntent(context, item),
						PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
					)
					pill.setOnClickPendingIntent(R.id.widget_week_event_text, pi)
					rv.addView(colId, pill)
					slot++
				}
				val hidden = day.untimed.size - shown
				if (hidden > 0) {
					val more = RemoteViews(context.packageName, R.layout.widget_week_event)
					more.setTextViewText(R.id.widget_week_event_text, "+$hidden")
					more.setInt(R.id.widget_week_event_text, "setBackgroundResource", 0)
					more.setTextColor(R.id.widget_week_event_text, palette.onSurfaceVariant)
					more.setOnClickPendingIntent(R.id.widget_week_event_text, dayPi)
					rv.addView(colId, more)
				}
			}
		}
	}

	private fun bindMonthGrid(
		context: Context,
		rv: RemoteViews,
		appWidgetId: Int,
		weeks: List<List<WidgetMonthCell>>,
		barSlots: Int,
		palette: WidgetPalette,
	) {
		for (dowId in MONTH_DOW_IDS) rv.setTextColor(dowId, palette.onSurfaceVariant)
		var cellIndex = 0
		for (w in MONTH_ROW_IDS.indices) {
			val rowId = MONTH_ROW_IDS[w]
			val divId = MONTH_DIV_IDS[w]
			rv.removeAllViews(rowId)
			if (w < weeks.size) {
				rv.setViewVisibility(divId, View.VISIBLE)
				rv.setInt(divId, "setBackgroundColor", palette.outline)
				rv.setViewVisibility(rowId, View.VISIBLE)
				for (cell in weeks[w]) {
					val cellRv = RemoteViews(context.packageName, R.layout.widget_month_cell)
					cellRv.setTextViewText(R.id.widget_cell_day, cell.date.dayOfMonth.toString())
					cellRv.setInt(
						R.id.widget_cell_root,
						"setBackgroundColor",
						when {
							cell.isToday -> palette.surfaceHigh
							cell.inMonth -> Color.TRANSPARENT
							else -> palette.surfaceLow
						},
					)
					cellRv.setInt(R.id.widget_cell_day, "setBackgroundResource", if (cell.isToday) palette.todayPillBg else 0)
					cellRv.setTextColor(
						R.id.widget_cell_day,
						when {
							cell.isToday -> palette.onPrimary
							cell.inMonth -> palette.onSurface
							else -> palette.onSurfaceVariant
						},
					)
					val total = cell.titles.size
					val shown = if (total > barSlots) maxOf(0, barSlots - 1) else total
					for (b in MONTH_CELL_BAR_IDS.indices) {
						val barId = MONTH_CELL_BAR_IDS[b]
						if (b < shown) {
							cellRv.setViewVisibility(barId, View.VISIBLE)
							cellRv.setTextViewText(barId, cell.titles[b])
							cellRv.setInt(barId, "setBackgroundResource", palette.barBg)
							cellRv.setTextColor(barId, palette.onSecondaryContainer)
						} else {
							cellRv.setViewVisibility(barId, View.GONE)
						}
					}
					val hidden = total - shown
					if (hidden > 0) {
						cellRv.setViewVisibility(R.id.widget_cell_more, View.VISIBLE)
						cellRv.setTextViewText(R.id.widget_cell_more, "+$hidden")
						cellRv.setTextColor(R.id.widget_cell_more, palette.onSurfaceVariant)
					} else {
						cellRv.setViewVisibility(R.id.widget_cell_more, View.GONE)
					}
					val dayPi = PendingIntent.getActivity(
						context,
						appWidgetId * 1000 + 30 + cellIndex,
						WidgetActions.openTimelineIntent(context, Level.DAY, cell.date),
						PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
					)
					cellRv.setOnClickPendingIntent(R.id.widget_cell_root, dayPi)
					rv.addView(rowId, cellRv)
					cellIndex++
				}
			} else {
				rv.setViewVisibility(divId, View.GONE)
				rv.setViewVisibility(rowId, View.GONE)
			}
		}
	}

	private fun stepPendingIntent(context: Context, appWidgetId: Int, delta: Int): PendingIntent {
		val intent = Intent(context, TimelineWidgetProvider::class.java).apply {
			action = ACTION_STEP
			data = Uri.parse("orgpalm://widget/$appWidgetId/step/$delta")
			putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
			putExtra(EXTRA_DELTA, delta)
		}
		return PendingIntent.getBroadcast(
			context,
			appWidgetId * 1000 + (if (delta < 0) 4 else 5),
			intent,
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
		)
	}
}

// Exposes Capture as a normal launcher shortcut icon (placeable on the home screen or dock).
class CaptureShortcutActivity : ComponentActivity() {
	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val sm = getSystemService(ShortcutManager::class.java)
		val result = if (sm != null) {
			val shortcut = ShortcutInfo.Builder(this, "capture")
				.setShortLabel(getString(R.string.widget_capture_label))
				.setIcon(Icon.createWithResource(this, R.drawable.ic_capture_icon))
				.setIntent(WidgetActions.captureIntent(this))
				.build()
			sm.createShortcutResultIntent(shortcut)
		} else {
			@Suppress("DEPRECATION")
			Intent().apply {
				putExtra(Intent.EXTRA_SHORTCUT_INTENT, WidgetActions.captureIntent(this@CaptureShortcutActivity))
				putExtra(Intent.EXTRA_SHORTCUT_NAME, getString(R.string.widget_capture_label))
				putExtra(
					Intent.EXTRA_SHORTCUT_ICON_RESOURCE,
					Intent.ShortcutIconResource.fromContext(this@CaptureShortcutActivity, R.drawable.ic_capture_icon),
				)
			}
		}
		setResult(RESULT_OK, result)
		finish()
	}
}

// Resizable Day / Week / Month widget with persisted view selector buttons.
class TimelineWidgetProvider : AppWidgetProvider() {
	override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
		val appContext = context.applicationContext
		Widgets.runAsync(this) {
			Widgets.loadFiles(appContext, forceDisk = true)
			for (id in appWidgetIds) {
				Widgets.updateTimeline(appContext, appWidgetManager, id, forceDisk = false, notifyList = true, scrollToStart = true)
			}
		}
	}

	override fun onAppWidgetOptionsChanged(
		context: Context,
		appWidgetManager: AppWidgetManager,
		appWidgetId: Int,
		newOptions: Bundle,
	) {
		val appContext = context.applicationContext
		Widgets.runAsync(this) {
			Widgets.updateTimeline(appContext, appWidgetManager, appWidgetId, forceDisk = false, notifyList = false, scrollToStart = false)
		}
	}

	override fun onDeleted(context: Context, appWidgetIds: IntArray) {
		Widgets.clear(context, appWidgetIds)
	}

	override fun onReceive(context: Context, intent: Intent) {
		super.onReceive(context, intent)
		val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
		if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
		val appContext = context.applicationContext
		val manager = AppWidgetManager.getInstance(appContext)
		when (intent.action) {
			Widgets.ACTION_SET_MODE -> {
				val level = WidgetModel.parseLevel(intent.getStringExtra(WidgetActions.EXTRA_LEVEL))
				Widgets.setLevel(appContext, appWidgetId, level)
				Widgets.runAsync(this) {
					Widgets.updateTimeline(appContext, manager, appWidgetId, forceDisk = false, notifyList = true, scrollToStart = true)
				}
			}
			Widgets.ACTION_STEP -> {
				val delta = intent.getIntExtra(Widgets.EXTRA_DELTA, 0)
				if (delta != 0) {
					Widgets.stepOffset(appContext, appWidgetId, delta)
					Widgets.runAsync(this) {
						Widgets.updateTimeline(appContext, manager, appWidgetId, forceDisk = false, notifyList = true, scrollToStart = false)
					}
				}
			}
		}
	}
}

class TimelineWidgetService : RemoteViewsService() {
	override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
		val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
		return TimelineRemoteViewsFactory(applicationContext, appWidgetId)
	}
}

private class TimelineRemoteViewsFactory(
	private val context: Context,
	private val appWidgetId: Int,
) : RemoteViewsService.RemoteViewsFactory {
	private var level: Level = Level.DAY
	private var dayRows: List<WidgetDayHourRow> = emptyList()
	private var weekRows: List<WidgetWeekHourRow> = emptyList()
	private var palette: WidgetPalette? = null

	private val dayEvIds = intArrayOf(R.id.widget_day_ev_0, R.id.widget_day_ev_1)
	private val weekVdivIds = intArrayOf(
		R.id.widget_wh_vdiv_0,
		R.id.widget_wh_vdiv_1,
		R.id.widget_wh_vdiv_2,
		R.id.widget_wh_vdiv_3,
		R.id.widget_wh_vdiv_4,
		R.id.widget_wh_vdiv_5,
		R.id.widget_wh_vdiv_6,
	)
	private val weekCellIds = intArrayOf(
		R.id.widget_wh_cell_0,
		R.id.widget_wh_cell_1,
		R.id.widget_wh_cell_2,
		R.id.widget_wh_cell_3,
		R.id.widget_wh_cell_4,
		R.id.widget_wh_cell_5,
		R.id.widget_wh_cell_6,
	)
	private val weekEvIds = intArrayOf(
		R.id.widget_wh_ev_0,
		R.id.widget_wh_ev_1,
		R.id.widget_wh_ev_2,
		R.id.widget_wh_ev_3,
		R.id.widget_wh_ev_4,
		R.id.widget_wh_ev_5,
		R.id.widget_wh_ev_6,
	)

	override fun onCreate() {}

	override fun onDataSetChanged() {
		val token = Binder.clearCallingIdentity()
		try {
			level = Widgets.getLevel(context, appWidgetId)
			val offset = Widgets.getOffset(context, appWidgetId)
			val today = LocalDate.now()
			val focus = WidgetModel.focusDate(level, today, offset)
			palette = runBlocking(Dispatchers.IO) { WidgetPalette.of(context) }
			val files = runBlocking(Dispatchers.IO) { Widgets.loadFiles(context, forceDisk = false) }
			when (level) {
				Level.DAY -> {
					dayRows = WidgetModel.dayHourRows(files, focus, today)
					weekRows = emptyList()
				}
				Level.WEEK -> {
					dayRows = emptyList()
					weekRows = WidgetModel.weekHourRows(files, focus, today)
				}
				Level.MONTH -> {
					dayRows = emptyList()
					weekRows = emptyList()
				}
			}
		} finally {
			Binder.restoreCallingIdentity(token)
		}
	}

	override fun onDestroy() {
		dayRows = emptyList()
		weekRows = emptyList()
	}

	override fun getCount(): Int = when (level) {
		Level.DAY -> dayRows.size
		Level.WEEK -> weekRows.size
		Level.MONTH -> 0
	}

	override fun getViewAt(position: Int): RemoteViews {
		val p = palette ?: runBlocking(Dispatchers.IO) { WidgetPalette.of(context) }
		return if (level == Level.WEEK) {
			val row = weekRows.getOrNull(position) ?: return RemoteViews(context.packageName, R.layout.widget_week_hour_row)
			RemoteViews(context.packageName, R.layout.widget_week_hour_row).apply {
				setTextViewText(R.id.widget_hour_label, row.label)
				setTextColor(R.id.widget_hour_label, p.onSurfaceVariant)
				setInt(R.id.widget_hour_hline, "setBackgroundColor", p.outline)
				for (d in 0 until 7) {
					setInt(weekVdivIds[d], "setBackgroundColor", p.outline)
					val cell = row.cells[d]
					setInt(weekCellIds[d], "setBackgroundColor", if (cell.isToday) p.surfaceHigh else Color.TRANSPARENT)
					setOnClickFillInIntent(weekCellIds[d], WidgetActions.openTimelineFillIn(Level.DAY, cell.date))
					val slot = cell.slot
					if (slot != null) {
						setViewVisibility(weekEvIds[d], View.VISIBLE)
						setTextViewText(weekEvIds[d], if (slot.isStart) slot.entry.title else "")
						setInt(weekEvIds[d], "setBackgroundResource", p.timedBlockBg)
						setTextColor(weekEvIds[d], p.onPrimaryContainer)
						setOnClickFillInIntent(weekEvIds[d], WidgetActions.openEntryFillIn(slot.entry))
					} else {
						setViewVisibility(weekEvIds[d], View.GONE)
					}
				}
			}
		} else {
			val row = dayRows.getOrNull(position) ?: return RemoteViews(context.packageName, R.layout.widget_day_hour_row)
			RemoteViews(context.packageName, R.layout.widget_day_hour_row).apply {
				setTextViewText(R.id.widget_hour_label, row.label)
				setTextColor(R.id.widget_hour_label, p.onSurfaceVariant)
				setInt(R.id.widget_hour_hline, "setBackgroundColor", p.outline)
				setInt(R.id.widget_hour_vdiv, "setBackgroundColor", p.outline)
				setInt(R.id.widget_day_slot_container, "setBackgroundColor", if (row.isToday) p.surfaceHigh else Color.TRANSPARENT)
				setOnClickFillInIntent(R.id.widget_day_slot_container, WidgetActions.openTimelineFillIn(Level.DAY, row.date))
				for (i in dayEvIds.indices) {
					val slot = row.slots.getOrNull(i)
					if (slot != null) {
						setViewVisibility(dayEvIds[i], View.VISIBLE)
						val text = if (slot.isStart) {
							val t = slot.entry.timeText
							if (t != null) "$t ${slot.entry.title}" else slot.entry.title
						} else {
							""
						}
						setTextViewText(dayEvIds[i], text)
						setInt(dayEvIds[i], "setBackgroundResource", p.timedBlockBg)
						setTextColor(dayEvIds[i], p.onPrimaryContainer)
						setOnClickFillInIntent(dayEvIds[i], WidgetActions.openEntryFillIn(slot.entry))
					} else {
						setViewVisibility(dayEvIds[i], View.GONE)
					}
				}
			}
		}
	}

	override fun getLoadingView(): RemoteViews? = null

	override fun getViewTypeCount(): Int = 2

	override fun getItemId(position: Int): Long = position.toLong()

	override fun hasStableIds(): Boolean = false
}
