package com.rearman.orgpalm.org

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.Locale

enum class RepeatUnit(val code: Char) {
	HOUR('h'),
	DAY('d'),
	WEEK('w'),
	MONTH('m'),
	YEAR('y');

	companion object {
		fun of(code: Char): RepeatUnit? = entries.firstOrNull { it.code == code }
	}
}

// An Org repeater: the mark ("+", ".+", or "++") kept as written, the count, the unit, and a habit's
// maximum interval ("/3d" in ".+1d/3d"), kept as written.
data class Repeater(val mark: String, val value: Int, val unit: RepeatUnit, val habit: String? = null) {
	init {
		require(mark == "+" || mark == ".+" || mark == "++") { "Bad repeater mark: $mark" }
		require(value >= 0) { "Negative repeater: $value" }
	}

	override fun toString(): String = "$mark$value${unit.code}${habit.orEmpty()}"

	companion object {
		fun parse(text: String): Repeater? = parse(text, 0, text.length)

		internal fun parse(text: String, start: Int, end: Int): Repeater? {
			if (end - start < 3) return null
			val mark: String
			var i = start
			when (text[i]) {
				'.' -> {
					if (i + 1 >= end || text[i + 1] != '+') return null
					mark = ".+"
					i += 2
				}
				'+' -> {
					if (i + 1 < end && text[i + 1] == '+') {
						mark = "++"
						i += 2
					} else {
						mark = "+"
						i += 1
					}
				}
				else -> return null
			}
			val numStart = i
			var value = 0
			while (i < end && text[i] in '0'..'9') {
				val d = text[i] - '0'
				if (value > (Int.MAX_VALUE - d) / 10) return null
				value = value * 10 + d
				i++
			}
			if (i == numStart || i >= end) return null
			val unit = RepeatUnit.of(text[i++]) ?: return null
			val habit: String?
			if (i == end) {
				habit = null
			} else {
				val habitStart = i
				if (text[i++] != '/') return null
				val hNumStart = i
				while (i < end && text[i] in '0'..'9') i++
				if (i == hNumStart || i != end - 1 || RepeatUnit.of(text[i]) == null) return null
				habit = text.substring(habitStart, end)
			}
			return Repeater(mark, value, unit, habit)
		}
	}
}

// An Org timestamp: <2026-11-23 Mon 09:00-10:00 +2w -1d> when active, [...] when inactive. The day name
// is not kept; format() writes the English one, as Org does under the C locale. [warning] is the
// warning or delay cookie ("-2d" or "--2d") as written, and [warningFirst] records that it came ahead
// of the repeater, since Org's agenda repeats a plain timestamp only when the repeater ends it.
data class Timestamp(
	val date: LocalDate,
	val start: LocalTime? = null,
	val end: LocalTime? = null,
	val repeater: Repeater? = null,
	val warning: String? = null,
	val active: Boolean = true,
	val warningFirst: Boolean = false,
) {
	init {
		require(end == null || start != null) { "An end time needs a start time" }
		require(warning == null || isValidWarning(warning)) { "Bad warning: $warning" }
	}

	fun format(): String = buildString {
		append(if (active) '<' else '[')
		append(date.toString())
		append(' ').append(DAY_NAMES[date.dayOfWeek.value - 1])
		if (start != null) {
			append(' ').append(hhmm(start))
			if (end != null) append('-').append(hhmm(end))
		}
		val tail = listOfNotNull(repeater?.toString(), warning)
		for (part in if (warningFirst) tail.asReversed() else tail) append(' ').append(part)
		append(if (active) '>' else ']')
	}

	// The dates from [from] to [to] (inclusive) on which Org's agenda shows this as a plain timestamp
	// (one in a heading's text, as an event's are). The agenda shows an active timestamp on its date and,
	// when the timestamp ends in a repeater w/ a count above zero, on every repeat; a warning after the
	// repeater keeps it from repeating. repeats.txt checks this against Emacs.
	fun occurrences(from: LocalDate, to: LocalDate): List<LocalDate> {
		if (!active || to.isBefore(from)) return emptyList()
		val r = repeater
		if (r == null || r.value == 0 || (warning != null && !warningFirst)) {
			return if (inWindow(date, from, to)) listOf(date) else emptyList()
		}
		return repeatDates(r, from, to)
	}

	// The dates from [from] to [to] on which Org's agenda shows this timestamp on a SCHEDULED or a
	// DEADLINE line, for dates after today. Here the repeater counts in either order w/ the warning. A
	// delay on a SCHEDULED line ("-2d") hides the first date. A missed item on today is pastDue's, & a
	// deadline's warning on today is dueSoon's.
	fun planningDates(from: LocalDate, to: LocalDate, scheduled: Boolean): List<LocalDate> {
		if (!active || to.isBefore(from)) return emptyList()
		val r = repeater
		val dates = if (r == null || r.value == 0) {
			if (inWindow(date, from, to)) listOf(date) else emptyList()
		} else {
			repeatDates(r, from, to)
		}
		return if (scheduled && warning != null) dates.filter { it != date } else dates
	}

	// Whether Org's agenda shows this SCHEDULED or DEADLINE stamp on [today] as a missed item: an active
	// stamp dated before today, on a SCHEDULED line once its delay ("-2d") has run, as
	// org-agenda-get-scheduled & org-agenda-get-deadlines show it until the entry is done. The date is
	// the one written, not its last repeat (org-agenda-prefer-last-repeat nil). Limit:
	// org-scheduled-past-days & org-deadline-past-days (10000 days) are not read.
	fun pastDue(today: LocalDate, scheduled: Boolean): Boolean {
		if (!active || !date.isBefore(today)) return false
		return !scheduled || ChronoUnit.DAYS.between(date, today) >= delayDays()
	}

	// Whether Org's agenda warns of this DEADLINE stamp on [today]: an active stamp dated after today by
	// no more than its warning days, which org-get-wdays gives as the stamp's own cookie ("-3d"), else
	// [settingDays] (org-deadline-warning-days); a setting of zero or less wins as its absolute value.
	// Limit: org-agenda-skip-deadline-prewarning-if-scheduled (nil) is not read.
	fun dueSoon(today: LocalDate, settingDays: Int): Boolean {
		if (!active || !date.isAfter(today)) return false
		val days = when {
			settingDays <= 0 -> -settingDays.toLong()
			warning != null -> delayDays()
			else -> settingDays.toLong()
		}
		return ChronoUnit.DAYS.between(today, date) <= days
	}

	// The days of the warning or delay cookie, as org-get-wdays counts them: a month 30.4 days, a year
	// 365.25, an hour 1/24, rounded down.
	private fun delayDays(): Long {
		val m = warning?.let { DELAY.find(it) } ?: return 0
		val count = m.groupValues[1].toLongOrNull() ?: return 0
		val factor = when (m.groupValues[2]) {
			"w" -> 7.0
			"m" -> 30.4
			"y" -> 365.25
			"h" -> 0.041667
			else -> 1.0
		}
		return Math.floor(count * factor).toLong()
	}

	// The repeats in [from, to]. A month or year repeat adds whole months to the first of the start
	// month and then the start day less one, so a day past the month's end runs into the next month
	// (Jan 31 +1m gives Mar 3 in a common year): the arithmetic of org-closest-date, which
	// calendar-absolute-from-gregorian lets overflow.
	private fun repeatDates(r: Repeater, from: LocalDate, to: LocalDate): List<LocalDate> {
		if (date.isAfter(to)) return emptyList()
		val out = ArrayList<LocalDate>()
		when (r.unit) {
			RepeatUnit.DAY, RepeatUnit.WEEK -> {
				val step = r.value.toLong() * (if (r.unit == RepeatUnit.WEEK) 7 else 1)
				val first = if (from.isAfter(date)) Math.floorDiv(ChronoUnit.DAYS.between(date, from) + step - 1, step) else 0L
				var d = date.plusDays(first * step)
				while (!d.isAfter(to)) {
					out.add(d)
					d = d.plusDays(step)
				}
			}
			RepeatUnit.MONTH, RepeatUnit.YEAR -> {
				val step = r.value.toLong() * (if (r.unit == RepeatUnit.YEAR) 12 else 1)
				// Start at a repeat whose month is at least one before the month of [from]; an earlier
				// one cannot reach [from], since the overflow is under a month.
				var k = 0L
				if (from.isAfter(date)) k = maxOf(0L, (ChronoUnit.MONTHS.between(date.withDayOfMonth(1), from.withDayOfMonth(1)) - 1) / step)
				while (true) {
					val d = addMonths(date, k * step)
					if (d.isAfter(to)) break
					if (!d.isBefore(from)) out.add(d)
					k++
				}
			}
			RepeatUnit.HOUR -> {
				// The dates of start + k * N hours. Org's agenda also folds in org-extend-today-until
				// here (0 by default); repeats.txt checks two hourly rows.
				val step = r.value.toLong()
				val t0 = moment
				val fromT = from.atStartOfDay()
				val extraHour = if (t0.minute > 0) 1L else 0L
				var k = if (fromT.isAfter(t0)) {
					val hoursToFrom = ChronoUnit.HOURS.between(t0, fromT) + extraHour
					(hoursToFrom + step - 1L) / step
				} else 0L
				while (true) {
					val d = t0.plusHours(k * step).toLocalDate()
					if (d.isAfter(to)) break
					if (!d.isBefore(from)) {
						out.add(d)
						val hoursToNext = ChronoUnit.HOURS.between(t0, d.plusDays(1).atStartOfDay()) + extraHour
						k = maxOf(k + 1L, (hoursToNext + step - 1L) / step)
					} else {
						k++
					}
				}
			}
		}
		return out
	}

	// This timestamp moved by [n] units, as org-timestamp-change moves it: days and weeks by days,
	// months and years w/ the overflow of addMonths, hours w/ the time (a time range keeps its length).
	fun shifted(n: Long, unit: RepeatUnit): Timestamp = when (unit) {
		RepeatUnit.DAY -> copy(date = date.plusDays(n))
		RepeatUnit.WEEK -> copy(date = date.plusDays(7 * n))
		RepeatUnit.MONTH -> copy(date = addMonths(date, n))
		RepeatUnit.YEAR -> copy(date = addMonths(date, 12 * n))
		RepeatUnit.HOUR -> at(moment.plusHours(n))
	}

	// The date and start time; midnight w/o a time.
	val moment: LocalDateTime get() = date.atTime(start ?: LocalTime.MIDNIGHT)

	// This timestamp moved to [time], its time range keeping its length.
	fun at(time: LocalDateTime): Timestamp {
		val s = start ?: return copy(date = time.toLocalDate())
		val length = end?.let { ChronoUnit.MINUTES.between(s, it) }
		val t = time.toLocalTime().withSecond(0).withNano(0)
		return copy(date = time.toLocalDate(), start = t, end = length?.let { t.plusMinutes(it) })
	}

	companion object {
		private val DAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
		private val DELAY = Regex("""(\d+)([hdwmy])""")

		// An active timestamp, or what looks like one, anywhere in a line.
		internal val ACTIVE = Regex("""<\d{4}-\d{2}-\d{2}[^<>\n]*>""")

		private fun inWindow(d: LocalDate, from: LocalDate, to: LocalDate): Boolean = !d.isBefore(from) && !d.isAfter(to)

		// The text of an Org time: "09:00".
		private fun hhmm(t: LocalTime): String = String.format(Locale.ROOT, "%02d:%02d", t.hour, t.minute)

		// [date] plus [months] as Emacs's encode-time counts it: the day past a month's end runs into
		// the next month (Jan 31 plus a month is Mar 3 in a common year).
		internal fun addMonths(date: LocalDate, months: Long): LocalDate =
			date.withDayOfMonth(1).plusMonths(months).plusDays((date.dayOfMonth - 1).toLong())

		private fun parseDigits(s: String, start: Int, end: Int): Int {
			var v = 0
			for (i in start until end) {
				val d = s[i] - '0'
				if (d !in 0..9) return -1
				v = v * 10 + d
			}
			return v
		}

		private fun parsePositiveLong(s: String, start: Int, end: Int): Long? {
			if (end <= start) return null
			var v = 0L
			for (i in start until end) {
				val d = s[i] - '0'
				if (d !in 0..9) return null
				if (v > (Long.MAX_VALUE - d) / 10L) return null
				v = v * 10L + d
			}
			return v
		}

		private fun parseTimePart(s: String, start: Int, end: Int): LocalTime? {
			val colon = s.indexOf(':', start)
			if (colon < 0 || colon >= end) return null
			val hLen = colon - start
			val mLen = end - colon - 1
			if (hLen !in 1..2 || mLen != 2) return null
			val h = parseDigits(s, start, colon)
			val m = parseDigits(s, colon + 1, end)
			if (h < 0 || m < 0 || h > 23 || m > 59) return null
			return LocalTime.of(h, m)
		}

		private fun isDayName(s: String, start: Int, end: Int): Boolean {
			val last = if (end > start && s[end - 1] == '.') end - 1 else end
			if (last <= start) return false
			for (i in start until last) {
				if (!Character.isLetter(s[i])) return false
			}
			return true
		}

		internal fun isValidWarning(s: String, start: Int = 0, end: Int = s.length): Boolean {
			if (end - start < 3 || s[start] != '-') return false
			var i = start + 1
			if (i < end && s[i] == '-') i++
			val digitsEnd = end - 1
			if (digitsEnd <= i) return false
			val unit = s[digitsEnd]
			if (unit != 'h' && unit != 'd' && unit != 'w' && unit != 'm' && unit != 'y') return false
			for (k in i until digitsEnd) {
				if (s[k] !in '0'..'9') return false
			}
			return true
		}

		// Parse one whole timestamp, active or inactive. Null for any other text, incl. a diary sexp, a
		// range, or a date or time that does not exist.
		fun parse(text: String): Timestamp? {
			val len = text.length
			if (len < 12) return null
			val active = when (text[0]) {
				'<' -> true
				'[' -> false
				else -> return null
			}
			if (text[len - 1] != (if (active) '>' else ']')) return null
			if (text[5] != '-' || text[8] != '-') return null
			val year = parseDigits(text, 1, 5)
			val month = parseDigits(text, 6, 8)
			val day = parseDigits(text, 9, 11)
			if (year < 0 || month < 0 || day < 0) return null
			val date = try {
				LocalDate.of(year, month, day)
			} catch (e: DateTimeException) {
				return null
			}
			val contentEnd = len - 1
			if (11 < contentEnd && !OrgDocument.isBlankChar(text[11])) return null
			var start: LocalTime? = null
			var end: LocalTime? = null
			var repeater: Repeater? = null
			var warning: String? = null
			var warningFirst = false
			var i = 11
			var tokenIndex = 0
			while (i < contentEnd) {
				while (i < contentEnd && OrgDocument.isBlankChar(text[i])) i++
				if (i >= contentEnd) break
				val tokStart = i
				while (i < contentEnd && !OrgDocument.isBlankChar(text[i])) i++
				val tokEnd = i
				val c = text[tokStart]
				when {
					tokenIndex == 0 && Character.isLetter(c) -> {
						if (!isDayName(text, tokStart, tokEnd)) return null
					}
					c in '0'..'9' && start == null -> {
						val dash = text.indexOf('-', tokStart)
						if (dash < 0 || dash >= tokEnd) {
							start = parseTimePart(text, tokStart, tokEnd) ?: return null
						} else {
							start = parseTimePart(text, tokStart, dash) ?: return null
							end = parseTimePart(text, dash + 1, tokEnd) ?: return null
						}
					}
					(c == '+' || c == '.') && repeater == null -> {
						repeater = Repeater.parse(text, tokStart, tokEnd) ?: return null
					}
					c == '-' && warning == null -> {
						if (!isValidWarning(text, tokStart, tokEnd)) return null
						val digitsStart = if (tokStart + 1 < tokEnd && text[tokStart + 1] == '-') tokStart + 2 else tokStart + 1
						if (parsePositiveLong(text, digitsStart, tokEnd - 1) == null) return null
						warning = text.substring(tokStart, tokEnd)
						warningFirst = repeater == null
					}
					else -> return null
				}
				tokenIndex++
			}
			if (repeater == null) warningFirst = false
			return Timestamp(date, start, end, repeater, warning, active, warningFirst)
		}
	}
}
