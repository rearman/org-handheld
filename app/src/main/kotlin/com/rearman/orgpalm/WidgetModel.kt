package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.IdentityHashMap

// Pure JVM-testable projection & date logic backing the resizable timeline home-screen widget.
sealed interface WidgetListItem {
	data class EntryRow(
		val date: LocalDate,
		val level: Level,
		val uri: String,
		val lineIndex: Int,
		val headingLine: String,
		val timeText: String?,
		val title: String,
		val timed: Boolean,
	) : WidgetListItem
}

data class WidgetHourSlot(
	val entry: WidgetListItem.EntryRow,
	val isStart: Boolean,
)

data class WidgetDayHourRow(
	val hour: Int,
	val label: String,
	val date: LocalDate,
	val isToday: Boolean,
	val slots: List<WidgetHourSlot>,
)

data class WidgetWeekHourCell(
	val date: LocalDate,
	val isToday: Boolean,
	val slot: WidgetHourSlot?,
)

data class WidgetWeekHourRow(
	val hour: Int,
	val label: String,
	val cells: List<WidgetWeekHourCell>,
)

data class WidgetWeekDay(
	val date: LocalDate,
	val label: String,
	val isToday: Boolean,
	val untimed: List<WidgetListItem.EntryRow>,
	val timed: List<WidgetListItem.EntryRow>,
)

data class WidgetMonthCell(
	val date: LocalDate,
	val inMonth: Boolean,
	val isToday: Boolean,
	val titles: List<String>,
)

object WidgetModel {
	const val FIRST_HOUR = 7
	val HOUR_LABELS: List<String> = List(24) { "%02d:00".format(it) }

	private val WEEK_START = DayOfWeek.SUNDAY
	private val TITLE_DAY = DateTimeFormatter.ofPattern("EEE, MMM d")
	private val TITLE_SHORT = DateTimeFormatter.ofPattern("MMM d")
	private val TITLE_MONTH = DateTimeFormatter.ofPattern("MMMM yyyy")
	private val DAY_SHORT = DateTimeFormatter.ofPattern("EEE d")
	private val TIME = DateTimeFormatter.ofPattern("HH:mm")

	fun parseLevel(raw: String?): Level =
		raw?.let { runCatching { Level.valueOf(it) }.getOrNull() } ?: Level.DAY

	fun weekOf(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(WEEK_START))

	fun focusDate(level: Level, today: LocalDate, offset: Int): LocalDate = when (level) {
		Level.DAY -> today.plusDays(offset.toLong())
		Level.WEEK -> today.plusWeeks(offset.toLong())
		Level.MONTH -> today.plusMonths(offset.toLong())
	}

	fun headerTitle(level: Level, focus: LocalDate): String = when (level) {
		Level.DAY -> TITLE_DAY.format(focus)
		Level.WEEK -> weekOf(focus).let { "${TITLE_SHORT.format(it)} – ${TITLE_SHORT.format(it.plusDays(6))}" }
		Level.MONTH -> TITLE_MONTH.format(focus)
	}

	fun dayUntimed(files: List<Pair<String, OrgFile>>, focus: LocalDate, today: LocalDate): List<WidgetListItem.EntryRow> {
		val uriByFile = uriMap(files)
		val day = Agenda.days(files.map { it.second }, focus, focus, today).firstOrNull() ?: return emptyList()
		return day.rows
			.filter { isCalendarRow(it) && it.time == null }
			.map { row -> toEntryRow(row, focus, Level.DAY, uriByFile) }
	}

	fun dayHourRows(files: List<Pair<String, OrgFile>>, focus: LocalDate, today: LocalDate): List<WidgetDayHourRow> {
		val uriByFile = uriMap(files)
		val day = Agenda.days(files.map { it.second }, focus, focus, today).firstOrNull()
		val buckets = Array(24) { ArrayList<WidgetHourSlot>() }
		if (day != null) {
			for (row in day.rows) {
				if (!isCalendarRow(row) || row.time == null) continue
				val entry = toEntryRow(row, focus, Level.DAY, uriByFile)
				val startHour = row.time.hour
				val endHour = ((CalendarLayout.minutesEnd(row) - 1) / 60).coerceIn(startHour, 23)
				for (h in startHour..endHour) {
					buckets[h].add(WidgetHourSlot(entry, isStart = h == startHour))
				}
			}
		}
		val isToday = focus == today
		return List(24) { h -> WidgetDayHourRow(h, HOUR_LABELS[h], focus, isToday, buckets[h]) }
	}

	fun weekDays(files: List<Pair<String, OrgFile>>, focus: LocalDate, today: LocalDate): List<WidgetWeekDay> {
		val uriByFile = uriMap(files)
		val start = weekOf(focus)
		val days = Agenda.days(files.map { it.second }, start, start.plusDays(6), today)
		return days.map { day ->
			val untimed = ArrayList<WidgetListItem.EntryRow>()
			val timed = ArrayList<WidgetListItem.EntryRow>()
			for (row in day.rows) {
				if (!isCalendarRow(row)) continue
				val item = toEntryRow(row, day.date, Level.WEEK, uriByFile)
				if (item.timed) timed.add(item) else untimed.add(item)
			}
			WidgetWeekDay(
				date = day.date,
				label = DAY_SHORT.format(day.date),
				isToday = day.date == today,
				untimed = untimed,
				timed = timed,
			)
		}
	}

	fun weekHourRows(files: List<Pair<String, OrgFile>>, focus: LocalDate, today: LocalDate): List<WidgetWeekHourRow> {
		val uriByFile = uriMap(files)
		val start = weekOf(focus)
		val days = Agenda.days(files.map { it.second }, start, start.plusDays(6), today)
		val grid = Array(24) { arrayOfNulls<WidgetHourSlot>(7) }
		days.forEachIndexed { dIdx, day ->
			for (row in day.rows) {
				if (!isCalendarRow(row) || row.time == null) continue
				val entry = toEntryRow(row, day.date, Level.WEEK, uriByFile)
				val startHour = row.time.hour
				val endHour = ((CalendarLayout.minutesEnd(row) - 1) / 60).coerceIn(startHour, 23)
				for (h in startHour..endHour) {
					if (grid[h][dIdx] == null) {
						grid[h][dIdx] = WidgetHourSlot(entry, isStart = h == startHour)
					}
				}
			}
		}
		return List(24) { h ->
			val cells = List(7) { dIdx ->
				val d = days[dIdx].date
				WidgetWeekHourCell(d, d == today, grid[h][dIdx])
			}
			WidgetWeekHourRow(h, HOUR_LABELS[h], cells)
		}
	}

	fun monthWeeks(files: List<Pair<String, OrgFile>>, focus: LocalDate, today: LocalDate): List<List<WidgetMonthCell>> {
		val first = focus.withDayOfMonth(1)
		val start = weekOf(first)
		val end = weekOf(first.plusMonths(1).minusDays(1)).plusDays(6)
		val days = Agenda.days(files.map { it.second }, start, end, today)
		val month = first.monthValue
		return days.map { day ->
			val rows = day.rows.filter(::isCalendarRow)
			WidgetMonthCell(
				date = day.date,
				inMonth = day.date.monthValue == month,
				isToday = day.date == today,
				titles = rows.map { it.title },
			)
		}.chunked(7)
	}

	// Matches Zoom.kt: calendar views exclude TODO entries (which saved filters show) and early deadline warnings.
	private fun isCalendarRow(row: AgendaRow): Boolean = row.entry.state == null && !row.early

	private fun uriMap(files: List<Pair<String, OrgFile>>): IdentityHashMap<OrgFile, String> =
		IdentityHashMap<OrgFile, String>(files.size).apply {
			for ((uri, file) in files) put(file, uri)
		}

	private fun toEntryRow(
		row: AgendaRow,
		date: LocalDate,
		level: Level,
		uriByFile: IdentityHashMap<OrgFile, String>,
	): WidgetListItem.EntryRow {
		val timeText = row.time?.let { start ->
			if (row.end != null) "${TIME.format(start)}–${TIME.format(row.end)}" else TIME.format(start)
		}
		val label = if (row.leaders.isEmpty()) row.title else (row.leaders + row.title).joinToString(" ")
		return WidgetListItem.EntryRow(
			date = date,
			level = level,
			uri = uriByFile[row.file] ?: "",
			lineIndex = row.entry.anchor.lineIndex,
			headingLine = row.entry.anchor.headingLine,
			timeText = timeText,
			title = label,
			timed = row.time != null,
		)
	}
}
