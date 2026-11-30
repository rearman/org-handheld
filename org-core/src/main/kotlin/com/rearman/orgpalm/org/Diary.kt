package com.rearman.orgpalm.org

import java.time.DateTimeException
import java.time.LocalDate
import java.time.Year
import java.time.YearMonth
import java.time.temporal.ChronoUnit

// A diary sexp, of a timestamp (<%%(...)>) or of a line that starts w/ one (%%(...) text), in one of
// the forms the app models (DESIGN.md section 3): diary-anniversary, diary-block, diary-cyclic,
// diary-date, and diary-float, w/ their dates in the american order (month, day, year) of
// calendar-date-style's default, and org-anniversary, w/ its date in the iso order (year, month, day).
// parse() gives null for any other sexp, which shows on no date. [entry] is the diary text after the
// sexp of a sexp line, & null for a sexp timestamp.
// Modeled as a sealed data-class hierarchy so Entry's value equality (equals/hashCode) works.
sealed class DiarySexp {
	abstract val entry: String?

	abstract fun matches(date: LocalDate): Boolean

	protected open fun count(date: LocalDate): Int? = null

	internal abstract fun withEntry(text: String): DiarySexp

	// The text Org's agenda shows for a sexp line on [date], as diary-sexp-entry gives it: the entry,
	// w/ an anniversary's years or a cyclic sexp's count formatted in, & as written for any other form.
	// Null for a sexp timestamp, a blank entry (Org shows "SEXP entry returned empty string"; the app,
	// the heading), or a date on which the sexp does not apply. Limit: Org splits a plain string result
	// at "; " into rows of their own; the app shows it whole.
	fun text(date: LocalDate): String? {
		val e = entry?.takeIf { it.isNotBlank() } ?: return null
		if (!matches(date)) return null
		val n = count(date) ?: return e
		return format(e, n)
	}

	// The dates from [from] to [to] on which the sexp applies.
	open fun dates(from: LocalDate, to: LocalDate): List<LocalDate> {
		val out = ArrayList<LocalDate>()
		var d = from
		while (!d.isAfter(to)) {
			if (matches(d)) out.add(d)
			d = d.plusDays(1)
		}
		return out
	}

	// One argument: a number, t (every value), nil, a quoted list of numbers, or aught else (a mark).
	internal sealed interface Arg {
		data class Num(val n: Int) : Arg
		data class Nums(val ns: Set<Int>) : Arg
		data object All : Arg
		data object Nil : Arg
		data object Other : Arg
	}

	internal data class DateMatch(val m: Arg, val d: Arg, val y: Arg, override val entry: String? = null) : DiarySexp() {
		override fun matches(date: LocalDate): Boolean =
			accepts(m, date.monthValue) == true && accepts(d, date.dayOfMonth) == true && accepts(y, date.year) == true

		override fun withEntry(text: String): DiarySexp = copy(entry = text)
	}

	internal data class Block(val from: LocalDate, val to: LocalDate, override val entry: String? = null) : DiarySexp() {
		override fun matches(date: LocalDate): Boolean = !date.isBefore(from) && !date.isAfter(to)

		override fun dates(from: LocalDate, to: LocalDate): List<LocalDate> {
			val start = maxOf(this.from, from)
			val end = minOf(this.to, to)
			if (start.isAfter(end)) return emptyList()
			val out = ArrayList<LocalDate>()
			var d = start
			while (!d.isAfter(end)) {
				out.add(d)
				d = d.plusDays(1)
			}
			return out
		}

		override fun withEntry(text: String): DiarySexp = copy(entry = text)
	}

	internal data class Anniversary(val mm: Int, val dd: Int, val yy: Int?, override val entry: String? = null) : DiarySexp() {
		override fun count(date: LocalDate): Int = if (yy == null) 100 else date.year - yy

		override fun matches(date: LocalDate): Boolean {
			// The anniversary of February 29 is March 1 in a common year.
			val leapDay = mm == 2 && dd == 29 && !date.isLeapYear
			return count(date) > 0 && date.monthValue == (if (leapDay) 3 else mm) && date.dayOfMonth == (if (leapDay) 1 else dd)
		}

		override fun dates(from: LocalDate, to: LocalDate): List<LocalDate> {
			if (to.isBefore(from) || mm !in 1..12 || dd !in 1..31) return emptyList()
			if (yy != null && to.year <= yy) return emptyList()
			val startYear = if (yy != null && yy >= from.year) yy + 1 else from.year
			val out = ArrayList<LocalDate>()
			for (y in startYear..to.year) {
				val leapDay = mm == 2 && dd == 29 && !Year.isLeap(y.toLong())
				val m = if (leapDay) 3 else mm
				val d = if (leapDay) 1 else dd
				if (d > YearMonth.of(y, m).lengthOfMonth()) continue
				val date = LocalDate.of(y, m, d)
				if (!date.isBefore(from) && !date.isAfter(to)) out.add(date)
			}
			return out
		}

		override fun withEntry(text: String): DiarySexp = copy(entry = text)
	}

	internal data class Cyclic(val start: LocalDate, val step: Long, override val entry: String? = null) : DiarySexp() {
		override fun count(date: LocalDate): Int = (ChronoUnit.DAYS.between(start, date) / step).toInt()

		override fun matches(date: LocalDate): Boolean {
			val diff = ChronoUnit.DAYS.between(start, date)
			return diff >= 0 && diff % step == 0L
		}

		override fun dates(from: LocalDate, to: LocalDate): List<LocalDate> {
			if (to.isBefore(from) || to.isBefore(start)) return emptyList()
			val first = if (from.isAfter(start)) Math.floorDiv(ChronoUnit.DAYS.between(start, from) + step - 1, step) else 0L
			val out = ArrayList<LocalDate>()
			var d = start.plusDays(first * step)
			while (!d.isAfter(to)) {
				out.add(d)
				d = d.plusDays(step)
			}
			return out
		}

		override fun withEntry(text: String): DiarySexp = copy(entry = text)
	}

	internal data class FloatMatch(
		val month: Arg,
		val dayName: Int,
		val n: Int,
		val day: Int?,
		override val entry: String? = null,
	) : DiarySexp() {
		override fun matches(date: LocalDate): Boolean = weekdayOf(date) == dayName && floats(month, dayName, n, day, date)

		override fun dates(from: LocalDate, to: LocalDate): List<LocalDate> {
			if (to.isBefore(from)) return emptyList()
			val reach = kotlin.math.abs(n).toLong() / 4L + 2L
			var m = from.withDayOfMonth(1).minusMonths(reach)
			val endMonth = to.withDayOfMonth(1).plusMonths(reach)
			val out = ArrayList<LocalDate>()
			while (!m.isAfter(endMonth)) {
				if (accepts(month, m.monthValue) == true) {
					val baseDay = day ?: if (n > 0) 1 else m.lengthOfMonth()
					val d = nthNamed(n, dayName, m.plusDays(baseDay - 1L))
					if (!d.isBefore(from) && !d.isAfter(to)) out.add(d)
				}
				m = m.plusMonths(1)
			}
			return out
		}

		override fun withEntry(text: String): DiarySexp = copy(entry = text)
	}

	companion object {
		// The text of a sexp timestamp: group 1 is the sexp w/o its outer parentheses.
		internal val STAMP = Regex("""<%%\(([^>\n]*)\)>""")

		// Bound diary-float's n and base day so malformed sexps cannot overflow or stall.
		private const val MAX_FLOAT_N = 53

		// The sexp of a diary sexp line w/o its outer parentheses, up to the parenthesis that closes it,
		// & the diary text after it w/o its outer blanks, or null for any other line or a sexp left open.
		fun lineSexp(line: String): Pair<String, String>? {
			val open = when {
				line.startsWith("%%(") -> 2
				line.startsWith("&%%(") -> 3
				else -> return null
			}
			var depth = 0
			var quoted = false
			var i = open
			while (i < line.length) {
				val c = line[i]
				when {
					quoted && c == '\\' -> { i += 2; continue }
					c == '"' -> quoted = !quoted
					quoted -> {}
					c == '(' -> depth++
					c == ')' -> if (--depth == 0) return line.substring(open + 1, i) to line.substring(i + 1).trim(' ', '\t')
				}
				i++
			}
			return null
		}

		// Emacs's format of an entry w/ the two arguments diary-anniversary & diary-cyclic pass: the
		// count & its ordinal suffix, each %d or %s taking the next, & %% a percent sign. Limit: any
		// other % sequence stays as written, where Emacs would format or fail on it.
		private fun format(entry: String, n: Int): String {
			val args = listOf(n.toString(), ordinalSuffix(n))
			var next = 0
			val out = StringBuilder()
			var i = 0
			while (i < entry.length) {
				val c = entry[i]
				val spec = entry.getOrNull(i + 1)
				when {
					c == '%' && spec == '%' -> { out.append('%'); i += 2 }
					c == '%' && (spec == 'd' || spec == 's') && next < args.size -> { out.append(args[next++]); i += 2 }
					else -> { out.append(c); i++ }
				}
			}
			return out.toString()
		}

		// diary-ordinal-suffix: "th" for 11 to 13 & for a last digit past 3, else st, nd, rd, or th.
		private fun ordinalSuffix(n: Int): String {
			val abs = kotlin.math.abs(n)
			return if (abs % 100 in 11..13 || abs % 10 > 3) "th" else listOf("th", "st", "nd", "rd")[abs % 10]
		}

		private val TOKEN = Regex(""""[^"]*"|'\([^()]*\)|[^\s()"']+""")
		private val INT = Regex("""-?\d+""")

		private fun arg(token: String): Arg = when {
			INT.matches(token) -> token.toIntOrNull()?.let { Arg.Num(it) } ?: Arg.Other
			token == "t" -> Arg.All
			token == "nil" -> Arg.Nil
			token.startsWith("'(") -> {
				val ns = OrgDocument.words(token.substring(2, token.length - 1)).map { it.toIntOrNull() }
				if (ns.any { it == null }) Arg.Other else Arg.Nums(ns.filterNotNull().toSet())
			}
			else -> Arg.Other
		}

		// A value test of diary-date and diary-float: a number, a list, or t.
		internal fun accepts(a: Arg, value: Int): Boolean? = when (a) {
			is Arg.Num -> a.n == value
			is Arg.Nums -> value in a.ns
			Arg.All -> true
			else -> null
		}

		// The date of month [m], day [d], year [y], a day past the month's end running into the next
		// month, as calendar-absolute-from-gregorian counts it.
		private fun date(m: Int, d: Int, y: Int): LocalDate = LocalDate.of(y, m, 1).plusDays((d - 1).toLong())

		// Sunday 0 to Saturday 6, as calendar-day-of-week counts.
		internal fun weekdayOf(d: LocalDate): Int = d.dayOfWeek.value % 7

		// The [n]th day named [dayName] on or after [base] (n > 0), or on or before it (n < 0), as
		// calendar-nth-named-absday finds it.
		private fun nthNamed(n: Int, dayName: Int, base: LocalDate): LocalDate =
			if (n > 0) base.plusDays(((dayName - weekdayOf(base) + 7) % 7 + 7L * (n - 1)))
			else base.minusDays(((weekdayOf(base) - dayName + 7) % 7 + 7L * (-n - 1)))

		private fun num(a: Arg?): Int? = (a as? Arg.Num)?.n

		// True when [args] holds [required] arguments and up to [optional] more (a year, a day, or a mark).
		private fun fits(args: List<Arg>, required: Int, optional: Int): Boolean = args.size in required..required + optional

		// The sexp w/o its outer parentheses, as STAMP gives it: "diary-float t 4 2".
		fun parse(sexp: String): DiarySexp? {
			if (sexp.replace(TOKEN, "").isNotBlank()) return null
			val tokens = TOKEN.findAll(sexp).map { it.value }.toList()
			if (tokens.isEmpty()) return null
			val a = tokens.drop(1).map { arg(it) }
			return try {
				when (tokens[0]) {
					"diary-date" -> if (!fits(a, 3, 1)) null else {
						val (m, d, y) = a
						if (listOf(m, d, y).any { accepts(it, 1) == null }) null
						else DateMatch(m, d, y)
					}
					"diary-block" -> {
						val n = a.take(6).map { num(it) }
						if (!fits(a, 6, 1) || n.any { it == null }) null else {
							Block(date(n[0]!!, n[1]!!, n[2]!!), date(n[3]!!, n[4]!!, n[5]!!))
						}
					}
					"diary-anniversary" -> {
						val mm = num(a.getOrNull(0))
						val dd = num(a.getOrNull(1))
						if (!fits(a, 2, 2) || mm == null || dd == null) null else Anniversary(mm, dd, num(a.getOrNull(2)))
					}
					// org-anniversary binds calendar-date-style to iso & calls diary-anniversary.
					"org-anniversary" -> {
						val yy = num(a.getOrNull(0))
						val mm = num(a.getOrNull(1))
						val dd = num(a.getOrNull(2))
						if (!fits(a, 3, 1) || yy == null || mm == null || dd == null) null else Anniversary(mm, dd, yy)
					}
					"diary-cyclic" -> {
						val n = a.take(4).map { num(it) }
						if (!fits(a, 4, 1) || n.any { it == null } || n[0]!! <= 0) null else {
							Cyclic(date(n[1]!!, n[2]!!, n[3]!!), n[0]!!.toLong())
						}
					}
					"diary-float" -> {
						val month = a.getOrNull(0)
						val dayName = num(a.getOrNull(1))
						val n = num(a.getOrNull(2))
						val day = num(a.getOrNull(3))
						val okN = n != null && n != 0 && n in -MAX_FLOAT_N..MAX_FLOAT_N
						val okDay = day == null || day in 1..31
						if (!fits(a, 3, 2) || month == null || accepts(month, 1) == null || dayName == null || dayName !in 0..6 || !okN || !okDay) null
						else FloatMatch(month, dayName, n!!, day)
					}
					else -> null
				}
			} catch (e: DateTimeException) {
				null
			}
		}

		// diary-float on [t]: some month of [month] near t whose base date (DAY, else the first of the
		// month for n > 0 and its last day for n < 0) has t as its nth [dayName]. The base months
		// searched reach |n| weeks and two months each way, past any base date that could reach t.
		internal fun floats(month: Arg, dayName: Int, n: Int, day: Int?, t: LocalDate): Boolean {
			val reach = kotlin.math.abs(n).toLong() / 4L + 2L
			val first = t.withDayOfMonth(1)
			for (k in -reach..reach) {
				val m = first.plusMonths(k)
				if (accepts(month, m.monthValue) != true) continue
				val baseDay = day ?: if (n > 0) 1 else m.lengthOfMonth()
				if (nthNamed(n, dayName, m.plusDays(baseDay - 1L)) == t) return true
			}
			return false
		}
	}
}
