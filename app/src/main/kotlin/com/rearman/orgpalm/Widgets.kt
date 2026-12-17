package com.rearman.orgpalm

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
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

// Deep-link actions launched from the home-screen widgets into MainActivity.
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

object Widgets {
	private const val PREFS = "widgets"
	private const val KEY_MODE = "mode_"
	private const val KEY_OFFSET = "offset_"
	private const val KEY_MENU = "menu_"

	internal const val ACTION_TOGGLE_MENU = "com.rearman.orgpalm.widget.TOGGLE_MENU"
	internal const val ACTION_SET_MODE = "com.rearman.orgpalm.widget.SET_MODE"
	internal const val ACTION_STEP = "com.rearman.orgpalm.widget.STEP"
	internal const val EXTRA_DELTA = "delta"

	private const val RECEIVER_TIMEOUT_MS = 8_000L
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

	private val WEEK_ROW_IDS = intArrayOf(
		R.id.widget_month_week_0,
		R.id.widget_month_week_1,
		R.id.widget_month_week_2,
		R.id.widget_month_week_3,
		R.id.widget_month_week_4,
		R.id.widget_month_week_5,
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
			.putBoolean(KEY_MENU + appWidgetId, false)
			.commit()
	}

	fun getOffset(context: Context, appWidgetId: Int): Int =
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_OFFSET + appWidgetId, 0)

	fun stepOffset(context: Context, appWidgetId: Int, delta: Int) {
		val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
		val next = prefs.getInt(KEY_OFFSET + appWidgetId, 0) + delta
		prefs.edit()
			.putInt(KEY_OFFSET + appWidgetId, next)
			.putBoolean(KEY_MENU + appWidgetId, false)
			.commit()
	}

	fun isMenuOpen(context: Context, appWidgetId: Int): Boolean =
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_MENU + appWidgetId, false)

	fun toggleMenu(context: Context, appWidgetId: Int) {
		val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
		val open = prefs.getBoolean(KEY_MENU + appWidgetId, false)
		prefs.edit().putBoolean(KEY_MENU + appWidgetId, !open).commit()
	}

	fun clear(context: Context, appWidgetIds: IntArray) {
		val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
		for (id in appWidgetIds) {
			editor.remove(KEY_MODE + id)
			editor.remove(KEY_OFFSET + id)
			editor.remove(KEY_MENU + id)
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
			updateTimeline(context, manager, id, forceDisk = false, notifyList = true)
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
	) {
		val level = getLevel(context, appWidgetId)
		val offset = getOffset(context, appWidgetId)
		val menuOpen = isMenuOpen(context, appWidgetId)
		val today = LocalDate.now()
		val focus = WidgetModel.focusDate(level, today, offset)

		val rv = RemoteViews(context.packageName, R.layout.widget_timeline)
		rv.setTextViewText(R.id.widget_title, WidgetModel.headerTitle(level, focus))
		rv.setTextViewText(R.id.widget_mode_label, level.label)

		val titlePi = PendingIntent.getActivity(
			context,
			appWidgetId * 100 + 1,
			WidgetActions.openTimelineIntent(context, level, focus),
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
		)
		rv.setOnClickPendingIntent(R.id.widget_title, titlePi)

		rv.setOnClickPendingIntent(R.id.widget_prev, stepPendingIntent(context, appWidgetId, -1))
		rv.setOnClickPendingIntent(R.id.widget_next, stepPendingIntent(context, appWidgetId, 1))
		rv.setOnClickPendingIntent(R.id.widget_mode_button, toggleMenuPendingIntent(context, appWidgetId))

		rv.setViewVisibility(R.id.widget_dropdown_menu, if (menuOpen) View.VISIBLE else View.GONE)
		bindOption(context, rv, appWidgetId, R.id.widget_option_day, Level.DAY, level == Level.DAY)
		bindOption(context, rv, appWidgetId, R.id.widget_option_week, Level.WEEK, level == Level.WEEK)
		bindOption(context, rv, appWidgetId, R.id.widget_option_month, Level.MONTH, level == Level.MONTH)

		if (level == Level.MONTH) {
			rv.setViewVisibility(R.id.widget_list, View.GONE)
			rv.setViewVisibility(R.id.widget_empty, View.GONE)
			rv.setViewVisibility(R.id.widget_month_grid, View.VISIBLE)
			val files = loadFiles(context, forceDisk)
			val weeks = WidgetModel.monthWeeks(files, focus, today)
			val options = manager.getAppWidgetOptions(appWidgetId)
			val minW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
			val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180)
			val compact = minW < 220 || minH < 170
			bindMonthGrid(context, rv, appWidgetId, weeks, compact)
			manager.updateAppWidget(appWidgetId, rv)
		} else {
			rv.setViewVisibility(R.id.widget_month_grid, View.GONE)
			rv.setViewVisibility(R.id.widget_list, View.VISIBLE)
			rv.setEmptyView(R.id.widget_list, R.id.widget_empty)
			rv.setOnClickPendingIntent(R.id.widget_empty, titlePi)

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
				appWidgetId * 100 + 2,
				templateIntent,
				PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
			)
			rv.setPendingIntentTemplate(R.id.widget_list, templatePi)
			manager.updateAppWidget(appWidgetId, rv)
			if (notifyList) {
				if (forceDisk) loadFiles(context, forceDisk = true)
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
	) {
		rv.setTextViewText(viewId, if (selected) "✓ ${option.label}" else option.label)
		rv.setInt(viewId, "setBackgroundResource", if (selected) R.drawable.widget_row_timed_bg else 0)
		rv.setTextColor(
			viewId,
			context.getColor(if (selected) R.color.widget_on_primary_container else R.color.widget_on_surface),
		)
		val intent = Intent(context, TimelineWidgetProvider::class.java).apply {
			action = ACTION_SET_MODE
			data = Uri.parse("orgpalm://widget/$appWidgetId/mode/${option.name}")
			putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
			putExtra(WidgetActions.EXTRA_LEVEL, option.name)
		}
		val pi = PendingIntent.getBroadcast(
			context,
			appWidgetId * 100 + 10 + option.ordinal,
			intent,
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
		)
		rv.setOnClickPendingIntent(viewId, pi)
	}

	private fun bindMonthGrid(
		context: Context,
		rv: RemoteViews,
		appWidgetId: Int,
		weeks: List<List<WidgetMonthCell>>,
		compact: Boolean,
	) {
		val onPrimary = context.getColor(R.color.widget_on_primary)
		val onSurface = context.getColor(R.color.widget_on_surface)
		val onSurfaceVariant = context.getColor(R.color.widget_on_surface_variant)
		var cellIndex = 0
		for (w in WEEK_ROW_IDS.indices) {
			val rowId = WEEK_ROW_IDS[w]
			rv.removeAllViews(rowId)
			if (w < weeks.size) {
				rv.setViewVisibility(rowId, View.VISIBLE)
				for (cell in weeks[w]) {
					val cellRv = RemoteViews(context.packageName, R.layout.widget_month_cell)
					cellRv.setTextViewText(R.id.widget_cell_day, cell.date.dayOfMonth.toString())
					cellRv.setInt(R.id.widget_cell_root, "setBackgroundResource", if (cell.isToday) R.drawable.widget_cell_today_bg else 0)
					cellRv.setInt(R.id.widget_cell_day, "setBackgroundResource", if (cell.isToday) R.drawable.widget_today_pill_bg else 0)
					cellRv.setTextColor(
						R.id.widget_cell_day,
						when {
							cell.isToday -> onPrimary
							cell.inMonth -> onSurface
							else -> onSurfaceVariant
						},
					)
					if (cell.count > 0) {
						cellRv.setViewVisibility(R.id.widget_cell_events, View.VISIBLE)
						cellRv.setTextViewText(R.id.widget_cell_events, if (compact) "•${cell.count}" else cell.summary)
					} else {
						cellRv.setViewVisibility(R.id.widget_cell_events, View.GONE)
					}
					val dayPi = PendingIntent.getActivity(
						context,
						appWidgetId * 100 + 20 + cellIndex,
						WidgetActions.openTimelineIntent(context, Level.DAY, cell.date),
						PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
					)
					cellRv.setOnClickPendingIntent(R.id.widget_cell_root, dayPi)
					rv.addView(rowId, cellRv)
					cellIndex++
				}
			} else {
				rv.setViewVisibility(rowId, View.GONE)
			}
		}
	}

	private fun toggleMenuPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
		val intent = Intent(context, TimelineWidgetProvider::class.java).apply {
			action = ACTION_TOGGLE_MENU
			data = Uri.parse("orgpalm://widget/$appWidgetId/menu")
			putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
		}
		return PendingIntent.getBroadcast(
			context,
			appWidgetId * 100 + 3,
			intent,
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
		)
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
			appWidgetId * 100 + (if (delta < 0) 4 else 5),
			intent,
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
		)
	}
}

// Home-screen button widget that launches MainActivity directly into the capture sheet.
class CaptureWidgetProvider : AppWidgetProvider() {
	override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
		val pi = PendingIntent.getActivity(
			context,
			0,
			WidgetActions.captureIntent(context),
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
		)
		for (id in appWidgetIds) {
			val rv = RemoteViews(context.packageName, R.layout.widget_capture)
			rv.setOnClickPendingIntent(R.id.widget_capture_root, pi)
			appWidgetManager.updateAppWidget(id, rv)
		}
	}
}

// Resizable Day / Week / Month widget with a persisted view selector dropdown.
class TimelineWidgetProvider : AppWidgetProvider() {
	override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
		val appContext = context.applicationContext
		Widgets.runAsync(this) {
			Widgets.loadFiles(appContext, forceDisk = true)
			for (id in appWidgetIds) {
				Widgets.updateTimeline(appContext, appWidgetManager, id, forceDisk = false, notifyList = true)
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
			Widgets.updateTimeline(appContext, appWidgetManager, appWidgetId, forceDisk = false, notifyList = false)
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
			Widgets.ACTION_TOGGLE_MENU -> {
				Widgets.toggleMenu(appContext, appWidgetId)
				Widgets.runAsync(this) {
					Widgets.updateTimeline(appContext, manager, appWidgetId, forceDisk = false, notifyList = false)
				}
			}
			Widgets.ACTION_SET_MODE -> {
				val level = WidgetModel.parseLevel(intent.getStringExtra(WidgetActions.EXTRA_LEVEL))
				Widgets.setLevel(appContext, appWidgetId, level)
				Widgets.runAsync(this) {
					Widgets.updateTimeline(appContext, manager, appWidgetId, forceDisk = false, notifyList = true)
				}
			}
			Widgets.ACTION_STEP -> {
				val delta = intent.getIntExtra(Widgets.EXTRA_DELTA, 0)
				if (delta != 0) {
					Widgets.stepOffset(appContext, appWidgetId, delta)
					Widgets.runAsync(this) {
						Widgets.updateTimeline(appContext, manager, appWidgetId, forceDisk = false, notifyList = true)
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
	private var items: List<WidgetListItem> = emptyList()

	override fun onCreate() {}

	override fun onDataSetChanged() {
		val token = Binder.clearCallingIdentity()
		try {
			val level = Widgets.getLevel(context, appWidgetId)
			val offset = Widgets.getOffset(context, appWidgetId)
			val today = LocalDate.now()
			val focus = WidgetModel.focusDate(level, today, offset)
			val files = runBlocking(Dispatchers.IO) { Widgets.loadFiles(context, forceDisk = false) }
			items = when (level) {
				Level.DAY -> WidgetModel.dayItems(files, focus, today)
				Level.WEEK -> WidgetModel.weekItems(files, focus, today)
				Level.MONTH -> emptyList()
			}
		} finally {
			Binder.restoreCallingIdentity(token)
		}
	}

	override fun onDestroy() {
		items = emptyList()
	}

	override fun getCount(): Int = items.size

	override fun getViewAt(position: Int): RemoteViews {
		val item = items.getOrNull(position) ?: return RemoteViews(context.packageName, R.layout.widget_day_header)
		return when (item) {
			is WidgetListItem.DayHeader -> RemoteViews(context.packageName, R.layout.widget_day_header).apply {
				setTextViewText(R.id.widget_day_header_text, item.label)
				setInt(
					R.id.widget_day_header_text,
					"setBackgroundResource",
					if (item.isToday) R.drawable.widget_today_pill_bg else 0,
				)
				setTextColor(
					R.id.widget_day_header_text,
					context.getColor(if (item.isToday) R.color.widget_on_primary else R.color.widget_primary),
				)
				setOnClickFillInIntent(R.id.widget_row_root, WidgetActions.openTimelineFillIn(Level.DAY, item.date))
			}
			is WidgetListItem.EntryRow -> RemoteViews(context.packageName, R.layout.widget_entry_row).apply {
				setInt(
					R.id.widget_row_root,
					"setBackgroundResource",
					if (item.timed) R.drawable.widget_row_timed_bg else R.drawable.widget_row_untimed_bg,
				)
				val ink = context.getColor(
					if (item.timed) R.color.widget_on_primary_container else R.color.widget_on_secondary_container,
				)
				if (item.timeText != null) {
					setViewVisibility(R.id.widget_entry_time, View.VISIBLE)
					setTextViewText(R.id.widget_entry_time, item.timeText)
					setTextColor(R.id.widget_entry_time, ink)
				} else {
					setViewVisibility(R.id.widget_entry_time, View.GONE)
				}
				setTextViewText(R.id.widget_entry_title, item.title)
				setTextColor(R.id.widget_entry_title, ink)
				setOnClickFillInIntent(R.id.widget_row_root, WidgetActions.openEntryFillIn(item))
			}
		}
	}

	override fun getLoadingView(): RemoteViews? = null

	override fun getViewTypeCount(): Int = 2

	override fun getItemId(position: Int): Long = position.toLong()

	override fun hasStableIds(): Boolean = false
}
