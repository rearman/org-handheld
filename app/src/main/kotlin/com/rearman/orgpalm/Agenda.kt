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

		// The span from [from], which starts at today as org-agenda-start-on-weekday nil starts it. The
		// todo list sorts as Org's todo strategy does (urgency-down, then file order), its urgency one
		// above the priority, as org-agenda-get-todos sets it.
		fun of(files: List<OrgFile>, from: LocalDate, today: LocalDate): Agenda {
			val todos = files.flatMap { file ->
				file.entries.filter { it.inTodoList }.map { val p = priority(it, file); AgendaRow(file, it, null, p, p + 1) }
			}
			return Agenda(days(files, from, from.plusDays(SPAN - 1), today), todos.sortedByDescending { it.urgency })
		}

		// Each day from [from] to [to] w/ its rows, sorted as Org's default agenda strategy sorts them
		// (time-up, urgency-down, then file order).
		fun days(files: List<OrgFile>, from: LocalDate, to: LocalDate, today: LocalDate): List<AgendaDay> {
			val byDate = LinkedHashMap<LocalDate, ArrayList<AgendaRow>>()
			var d = from
			while (!d.isAfter(to)) {
				byDate[d] = ArrayList()
				d = d.plusDays(1)
			}
			for (file in files) {
				val warningDays = file.settings.deadlineWarningDays
				for (e in file.entries) {
					val priority = priority(e, file)
					for (date in e.agendaDates(from, to, today, warningDays)) {
						byDate[date]?.add(rowFor(file, e, date, today, warningDays, priority))
					}
				}
			}
			val dayOrder = compareBy<AgendaRow, LocalTime?>(nullsLast()) { it.time }.thenByDescending { it.urgency }
			return byDate.map { (date, rows) -> AgendaDay(date, rows.sortedWith(dayOrder)) }
		}

		// Builds one AgendaRow for [e] on [d] in a single pass over its planning stamps, active stamps,
		// ranges, & diary sexps (avoiding repeated per-field scans).
		private fun rowFor(file: OrgFile, e: Entry, d: LocalDate, today: LocalDate, warningDays: Int, priority: Int): AgendaRow {
			val due = d == today && !e.done
			val schedOnDay = e.scheduled?.planningDates(d, d, scheduled = true)?.isNotEmpty() == true
			val schedPast = due && e.scheduled?.pastDue(today, scheduled = true) == true
			val deadOnDay = e.deadline?.planningDates(d, d, scheduled = false)?.isNotEmpty() == true
			val deadPast = due && e.deadline?.pastDue(today, scheduled = false) == true
			val deadSoon = due && e.deadline?.dueSoon(today, warningDays) == true

			val leaders = ArrayList<String>(2)
			e.scheduled?.let {
				when {
					schedPast -> leaders.add("Sched.${ChronoUnit.DAYS.between(it.date, today)}x:")
					schedOnDay -> leaders.add("Scheduled:")
				}
			}
			e.deadline?.let {
				when {
					deadPast -> leaders.add("${ChronoUnit.DAYS.between(it.date, today)} d. ago:")
					deadSoon -> leaders.add("In ${ChronoUnit.DAYS.between(today, it.date)} d.:")
					deadOnDay -> leaders.add("Deadline:")
				}
			}

			val stamped = e.activeStamps.any { it.occurrences(d, d).isNotEmpty() } ||
				e.ranges.any { d in it } ||
				e.sexps.any { it.matches(d) }
			val early = deadSoon && !deadOnDay && !schedOnDay && !schedPast && !stamped

			var bestUrgency = Int.MIN_VALUE
			if (schedOnDay || schedPast) {
				bestUrgency = maxOf(bestUrgency, 99 + ChronoUnit.DAYS.between(e.scheduled!!.date, d).toInt() + priority)
			}
			if (deadOnDay || deadPast || deadSoon) {
				bestUrgency = maxOf(bestUrgency, priority + if (d == today) ChronoUnit.DAYS.between(e.deadline!!.date, today).toInt() else 0)
			}
			if (stamped || bestUrgency == Int.MIN_VALUE) bestUrgency = maxOf(bestUrgency, priority)

			val stamp = stampOn(e, d)
			val text = e.sexps.firstNotNullOfOrNull { it.text(d) }
			return AgendaRow(file, e, stamp?.start, priority, bestUrgency, leaders, stamp?.end, early, text)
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
