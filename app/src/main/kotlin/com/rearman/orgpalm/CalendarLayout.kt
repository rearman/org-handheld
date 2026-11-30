package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.TimestampRange
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// A range of more than one day drawn as one bar over a stretch of days, from day [first] to day
// [last] of the stretch.
data class CalendarSpan(val row: AgendaRow, val first: Int, val last: Int)

// Pure calendar layout algorithms (timed lanes & multi-day span bars), kept separate from Compose so
// they can be unit-tested on the JVM.
object CalendarLayout {
	// A timed entry w/o an end takes this many minutes of the grid.
	const val POINT_MINUTES = 30

	private data class SpanKey(val file: OrgFile, val line: Int, val range: TimestampRange)

	// Whether [row] shows on [d] through a range of more than one day.
	fun inSpan(row: AgendaRow, d: LocalDate): Boolean =
		row.entry.ranges.any { it.multiDay && d in it }

	// The spans of a stretch of consecutive days: each range of more than one day that a row of the
	// stretch shows, cut to the stretch, once, in the order of its first day.
	fun spans(days: List<AgendaDay>): List<CalendarSpan> {
		val seen = HashSet<SpanKey>()
		val out = ArrayList<CalendarSpan>()
		days.forEachIndexed { i, day ->
			for (row in day.rows) {
				for (r in row.entry.ranges) {
					if (!r.multiDay || day.date !in r) continue
					if (!seen.add(SpanKey(row.file, row.entry.anchor.lineIndex, r))) continue
					out += CalendarSpan(row, i, minOf(days.lastIndex, i + ChronoUnit.DAYS.between(day.date, r.endDate).toInt()))
				}
			}
		}
		return out
	}

	// A lane per span, so that spans whose days overlap sit one above the other: each takes the first
	// lane free at its first day.
	fun spanLanes(spans: List<CalendarSpan>): List<Int> {
		if (spans.isEmpty()) return emptyList()
		var ends = IntArray(4)
		var laneCount = 0
		val out = ArrayList<Int>(spans.size)
		for (s in spans) {
			var lane = -1
			for (i in 0 until laneCount) {
				if (ends[i] < s.first) {
					lane = i
					break
				}
			}
			if (lane < 0) {
				lane = laneCount++
				if (lane >= ends.size) ends = ends.copyOf(ends.size * 2)
			}
			ends[lane] = s.last
			out.add(lane)
		}
		return out
	}

	// The minute of the day at which a timed row ends: its end, else POINT_MINUTES after its start, at
	// most midnight.
	fun minutesEnd(row: AgendaRow): Int = minutesEnd(row, row.time!!.toSecondOfDay() / 60)

	private fun minutesEnd(row: AgendaRow, from: Int): Int {
		val end = row.end?.takeIf { it.isAfter(row.time) }?.let { it.toSecondOfDay() / 60 } ?: (from + POINT_MINUTES)
		return minOf(end, 24 * 60)
	}

	// A lane per timed row, so that rows whose times overlap sit side by side: each row takes the first
	// lane free at its start.
	fun timedLanes(rows: List<AgendaRow>): List<Int> {
		if (rows.isEmpty()) return emptyList()
		var ends = IntArray(4)
		var laneCount = 0
		val out = ArrayList<Int>(rows.size)
		for (row in rows) {
			val from = row.time!!.toSecondOfDay() / 60
			var lane = -1
			for (i in 0 until laneCount) {
				if (ends[i] <= from) {
					lane = i
					break
				}
			}
			if (lane < 0) {
				lane = laneCount++
				if (lane >= ends.size) ends = ends.copyOf(ends.size * 2)
			}
			ends[lane] = minutesEnd(row, from)
			out.add(lane)
		}
		return out
	}
}
