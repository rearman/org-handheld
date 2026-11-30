package com.rearman.orgpalm

import com.rearman.orgpalm.org.Entry
import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.Timestamp
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

// One line of the agenda: the file & the entry, the time span at which it shows on its day (none for
// an untimed one or in the todo list), Org's priority & urgency values (higher ranks first), & Org's
// leaders ("Scheduled:", "Deadline:", "Sched.6x:", "3 d. ago:", "In 5 d.:"). [early] marks a row that
// only a coming deadline's warning puts on its day, which the Day & Week grids leave out. [text] is the
// text of a diary sexp line that applies on the row's day, which Org's agenda shows in place of the
// heading, & [title] the one the views show.
data class AgendaRow(
	val file: OrgFile,
	val entry: Entry,
	val time: LocalTime?,
	val priority: Int,
	val urgency: Int,
	val leaders: List<String> = emptyList(),
	val end: LocalTime? = null,
	val early: Boolean = false,
	val text: String? = null,
) {
	val title: String get() = text ?: entry.title
}

data class AgendaDay(val date: LocalDate, val rows: List<AgendaRow>)

// The Agenda zoom level: one block per day of the span, then the todo list, as Org's agenda w/ the
// todo list (C-c a n) shows them.
data class Agenda(val days: List<AgendaDay>, val todos: List<AgendaRow>) {
	companion object {
		// Org's org-agenda-span 'week.
		const val SPAN = 7L

		private const val FLAG_SCHED = 1
		private const val FLAG_SCHED_PAST = 2
		private const val FLAG_DEAD = 4
		private const val FLAG_DEAD_PAST = 8
		private const val FLAG_DEAD_SOON = 16
		private const val FLAG_STAMPED = 32

		private val DAY_ORDER = compareBy<AgendaRow, LocalTime?>(nullsLast()) { it.time }.thenByDescending { it.urgency }
		private val TODO_ORDER = compareByDescending<AgendaRow> { it.urgency }

		// The span from [from], which starts at today as org-agenda-start-on-weekday nil starts it. The
		// todo list sorts as Org's todo strategy does (urgency-down, then file order), its urgency one
		// above the priority, as org-agenda-get-todos sets it.
		fun of(files: List<OrgFile>, from: LocalDate, today: LocalDate): Agenda {
			val todos = ArrayList<AgendaRow>()
			for (file in files) {
				for (e in file.entries) {
					if (!e.inTodoList) continue
					val p = priority(e, file)
					todos.add(AgendaRow(file, e, null, p, p + 1))
				}
			}
			todos.sortWith(TODO_ORDER)
			return Agenda(days(files, from, from.plusDays(SPAN - 1), today), todos)
		}

		// Each day from [from] to [to] w/ its rows, sorted as Org's default agenda strategy sorts them
		// (time-up, urgency-down, then file order).
		fun days(files: List<OrgFile>, from: LocalDate, to: LocalDate, today: LocalDate): List<AgendaDay> {
			if (to.isBefore(from)) return emptyList()
			val dayCount = ChronoUnit.DAYS.between(from, to).toInt() + 1
			val dates = Array(dayCount) { from.plusDays(it.toLong()) }
			val buckets = Array(dayCount) { ArrayList<AgendaRow>() }
			val todayIdx = if (!today.isBefore(from) && !today.isAfter(to)) ChronoUnit.DAYS.between(from, today).toInt() else -1

			// Scratch arrays reused across entries to build each entry's rows in a single pass.
			val flags = IntArray(dayCount)
			val timedStart = arrayOfNulls<LocalTime>(dayCount)
			val timedEnd = arrayOfNulls<LocalTime>(dayCount)
			val sexpText = arrayOfNulls<String>(dayCount)
			val touched = IntArray(dayCount)

			for (file in files) {
				val warningDays = file.settings.deadlineWarningDays
				for (e in file.entries) {
					if (!e.inAgenda) continue
					val sched = e.scheduled
					val dead = e.deadline
					if (sched == null && dead == null && e.activeStamps.isEmpty() && e.ranges.isEmpty() && e.sexps.isEmpty()) continue

					var touchedCount = 0
					fun mark(idx: Int, bit: Int) {
						if (flags[idx] == 0) touched[touchedCount++] = idx
						flags[idx] = flags[idx] or bit
					}

					if (todayIdx >= 0 && !e.done) {
						if (sched != null && sched.pastDue(today, scheduled = true)) mark(todayIdx, FLAG_SCHED_PAST)
						if (dead != null) {
							if (dead.pastDue(today, scheduled = false)) mark(todayIdx, FLAG_DEAD_PAST)
							else if (dead.dueSoon(today, warningDays)) mark(todayIdx, FLAG_DEAD_SOON)
						}
					}

					if (sched != null) {
						for (d in sched.planningDates(from, to, scheduled = true)) {
							val idx = ChronoUnit.DAYS.between(from, d).toInt()
							mark(idx, FLAG_SCHED)
							if (sched.start != null && timedStart[idx] == null) {
								timedStart[idx] = sched.start
								timedEnd[idx] = sched.end
							}
						}
					}

					if (dead != null) {
						for (d in dead.planningDates(from, to, scheduled = false)) {
							val idx = ChronoUnit.DAYS.between(from, d).toInt()
							mark(idx, FLAG_DEAD)
							if (dead.start != null && timedStart[idx] == null) {
								timedStart[idx] = dead.start
								timedEnd[idx] = dead.end
							}
						}
					}

					for (ts in e.activeStamps) {
						for (d in ts.occurrences(from, to)) {
							val idx = ChronoUnit.DAYS.between(from, d).toInt()
							mark(idx, FLAG_STAMPED)
							if (ts.start != null && timedStart[idx] == null) {
								timedStart[idx] = ts.start
								timedEnd[idx] = ts.end
							}
						}
					}

					for (r in e.ranges) {
						if (r.endDate.isBefore(from) || r.startDate.isAfter(to)) continue
						val firstIdx = ChronoUnit.DAYS.between(from, maxOf(r.startDate, from)).toInt()
						val lastIdx = ChronoUnit.DAYS.between(from, minOf(r.endDate, to)).toInt()
						for (idx in firstIdx..lastIdx) mark(idx, FLAG_STAMPED)
						if (!r.multiDay && r.start.start != null && timedStart[firstIdx] == null) {
							timedStart[firstIdx] = r.start.start
							timedEnd[firstIdx] = r.end.start ?: r.start.end
						}
					}

					for (s in e.sexps) {
						for (d in s.dates(from, to)) {
							val idx = ChronoUnit.DAYS.between(from, d).toInt()
							mark(idx, FLAG_STAMPED)
							if (sexpText[idx] == null) s.text(d)?.let { sexpText[idx] = it }
						}
					}

					if (touchedCount == 0) continue

					val priority = priority(e, file)
					for (t in 0 until touchedCount) {
						val idx = touched[t]
						val f = flags[idx]
						val d = dates[idx]
						val schedOnDay = (f and FLAG_SCHED) != 0
						val schedPast = (f and FLAG_SCHED_PAST) != 0
						val deadOnDay = (f and FLAG_DEAD) != 0
						val deadPast = (f and FLAG_DEAD_PAST) != 0
						val deadSoon = (f and FLAG_DEAD_SOON) != 0
						val stamped = (f and FLAG_STAMPED) != 0

						val leaders = if (schedPast || schedOnDay || deadPast || deadSoon || deadOnDay) {
							ArrayList<String>(2).apply {
								if (schedPast) add("Sched.${ChronoUnit.DAYS.between(sched!!.date, today)}x:")
								else if (schedOnDay) add("Scheduled:")
								if (deadPast) add("${ChronoUnit.DAYS.between(dead!!.date, today)} d. ago:")
								else if (deadSoon) add("In ${ChronoUnit.DAYS.between(today, dead!!.date)} d.:")
								else if (deadOnDay) add("Deadline:")
							}
						} else {
							emptyList()
						}

						val early = deadSoon && !deadOnDay && !schedOnDay && !schedPast && !stamped

						var bestUrgency = Int.MIN_VALUE
						if (schedOnDay || schedPast) {
							bestUrgency = maxOf(bestUrgency, 99 + ChronoUnit.DAYS.between(sched!!.date, d).toInt() + priority)
						}
						if (deadOnDay || deadPast || deadSoon) {
							bestUrgency = maxOf(bestUrgency, priority + if (idx == todayIdx) ChronoUnit.DAYS.between(dead!!.date, today).toInt() else 0)
						}
						if (stamped || bestUrgency == Int.MIN_VALUE) bestUrgency = maxOf(bestUrgency, priority)

						buckets[idx].add(AgendaRow(file, e, timedStart[idx], priority, bestUrgency, leaders, timedEnd[idx], early, sexpText[idx]))
						flags[idx] = 0
						timedStart[idx] = null
						timedEnd[idx] = null
						sexpText[idx] = null
					}
				}
			}

			return List(dayCount) { i ->
				val rows = buckets[i]
				rows.sortWith(DAY_ORDER)
				AgendaDay(dates[i], rows)
			}
		}

		// The timed stamp that puts [e] on [d]: its SCHEDULED, its DEADLINE, an active stamp of its
		// text, or a same-day timed range, in that order. A multi-day range or a sexp gives none, nor
		// does a missed or coming date shown on today, as in Org.
		fun stampOn(e: Entry, d: LocalDate): Timestamp? {
			e.scheduled?.takeIf { it.start != null && it.planningDates(d, d, scheduled = true).isNotEmpty() }?.let { return it }
			e.deadline?.takeIf { it.start != null && it.planningDates(d, d, scheduled = false).isNotEmpty() }?.let { return it }
			e.activeStamps.firstOrNull { it.start != null && it.occurrences(d, d).isNotEmpty() }?.let { return it }
			e.ranges.firstOrNull { !it.multiDay && it.startDate == d && it.start.start != null }?.let { r ->
				return Timestamp(r.start.date, r.start.start, r.end.start ?: r.start.end)
			}
			return null
		}

		// Org's priority value, as org-get-priority gives it: 1000 times the distance of the entry's
		// cookie (org-priority-to-value: a number, else a letter's code), or of the default for none,
		// from the file's lowest priority. A higher value ranks first.
		fun priority(e: Entry, file: OrgFile): Int {
			val value = e.priority?.let { it.toIntOrNull() ?: it[0].code } ?: file.priorities.default
			return 1000 * (file.priorities.lowest - value)
		}
	}
}
