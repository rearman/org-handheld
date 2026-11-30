package com.rearman.orgpalm.org

import java.util.Locale

// One source line: its text w/o the terminator, and the terminator itself: "\n", "\r\n", or "" for a
// last line that has none.
data class Line(val text: String, val eol: String) {
	val raw: String get() = text + eol
}

// A heading of an OrgDocument. [start] is the index of the heading line, [end] the first line after its
// own section (the next heading of any level), and [subtreeEnd] the first line after its last
// descendant. The offsets are char offsets into OrgDocument.render(), the BOM included.
class Heading internal constructor(
	val level: Int,
	val start: Int,
	val end: Int,
	val subtreeEnd: Int,
	val startOffset: Int,
	val endOffset: Int,
	val subtreeEndOffset: Int,
) {
	var parent: Heading? = null
		private set
	private val childList = ArrayList<Heading>()
	val children: List<Heading> get() = childList

	internal fun attach(child: Heading) {
		child.parent = this
		childList.add(child)
	}
}

// A lossless tree of an Org file: the header lines before the first heading, then the headings, each
// w/ its exact span. render() gives back the input char for char.
class OrgDocument private constructor(val bom: Boolean, val lines: List<Line>) {
	// Every heading in document order.
	val headings: List<Heading>

	// The headings that have no parent.
	val roots: List<Heading>

	// The index of the first heading line, or lines.size when the file has no heading.
	val headerEnd: Int

	// The line ending that new lines take: the file's own (see splitLines), LF for a file w/o one.
	val lineEnding: String = lines.firstOrNull { it.eol.isNotEmpty() }?.eol ?: "\n"

	init {
		val offsets = IntArray(lines.size + 1)
		offsets[0] = if (bom) 1 else 0
		var headingCount = 0
		for (i in lines.indices) {
			val line = lines[i]
			offsets[i + 1] = offsets[i] + line.text.length + line.eol.length
			if (headingLevel(line.text) > 0) headingCount++
		}
		val starts = IntArray(headingCount)
		val levels = IntArray(headingCount)
		var idx = 0
		for (i in lines.indices) {
			val lv = headingLevel(lines[i].text)
			if (lv > 0) {
				starts[idx] = i
				levels[idx] = lv
				idx++
			}
		}
		val subtreeEnds = IntArray(headingCount) { lines.size }
		val pending = IntArray(headingCount)
		var topPending = 0
		for (k in 0 until headingCount) {
			while (topPending > 0 && levels[pending[topPending - 1]] >= levels[k]) {
				subtreeEnds[pending[--topPending]] = starts[k]
			}
			pending[topPending++] = k
		}
		val all = ArrayList<Heading>(headingCount)
		val top = ArrayList<Heading>()
		val stack = ArrayDeque<Heading>()
		for (k in 0 until headingCount) {
			val s = starts[k]
			val level = levels[k]
			val end = if (k + 1 < headingCount) starts[k + 1] else lines.size
			val subtreeEnd = subtreeEnds[k]
			val h = Heading(level, s, end, subtreeEnd, offsets[s], offsets[end], offsets[subtreeEnd])
			while (stack.isNotEmpty() && stack.last().level >= level) stack.removeLast()
			val parent = stack.lastOrNull()
			if (parent != null) parent.attach(h) else top.add(h)
			stack.addLast(h)
			all.add(h)
		}
		headings = all
		roots = top
		headerEnd = if (headingCount > 0) starts[0] else lines.size
	}

	private val keywordsByName: Map<String, List<String>> by lazy {
		val map = HashMap<String, MutableList<String>>()
		for (line in lines) {
			val text = line.text
			var p = 0
			while (p < text.length && isBlankChar(text[p])) p++
			if (p + 2 >= text.length || text[p] != '#' || text[p + 1] != '+') continue
			val colon = text.indexOf(':', p + 2)
			if (colon < p + 2) continue
			val key = text.substring(p + 2, colon).uppercase(Locale.ROOT)
			map.getOrPut(key) { ArrayList(2) }.add(text.substring(colon + 1))
		}
		map
	}

	fun render(): String = render(bom, lines)

	// The values of every "#+NAME:" line (case aside), in file order, each w/ the text after the colon
	// as written. Limit: a line inside a block counts, where Org's org-collect-keywords would skip it.
	fun keywordValues(name: String): List<String> = keywordsByName[name.uppercase(Locale.ROOT)] ?: emptyList()

	// The lines of a heading's own section, the heading line first.
	fun sectionLines(h: Heading): List<Line> = lines.subList(h.start, h.end)

	companion object {
		const val BOM = '\uFEFF'

		fun parse(text: String): OrgDocument {
			val bom = text.startsWith(BOM)
			return OrgDocument(bom, splitLines(text, if (bom) 1 else 0))
		}

		fun render(bom: Boolean, lines: List<Line>): String {
			var cap = if (bom) 1 else 0
			for (line in lines) cap += line.text.length + line.eol.length
			val sb = StringBuilder(cap)
			if (bom) sb.append(BOM)
			for (line in lines) sb.append(line.text).append(line.eol)
			return sb.toString()
		}

		// Split text into lines as Emacs reads them: CRLF lines when every line ending in the file is
		// CRLF, else LF lines w/ any carriage return kept as text (Emacs shows it as ^M). An edit then
		// treats a stray CR as Org does.
		fun splitLines(text: String, startIndex: Int = 0): List<Line> {
			val crlf = allCrlf(text, startIndex)
			val out = ArrayList<Line>(maxOf(16, (text.length - startIndex) / 40))
			var i = startIndex
			while (i < text.length) {
				val nl = text.indexOf('\n', i)
				if (nl < 0) {
					out.add(Line(text.substring(i), ""))
					break
				}
				out.add(if (crlf) Line(text.substring(i, nl - 1), "\r\n") else Line(text.substring(i, nl), "\n"))
				i = nl + 1
			}
			return out
		}

		private fun allCrlf(text: String, startIndex: Int): Boolean {
			var seen = false
			var nl = text.indexOf('\n', startIndex)
			while (nl >= 0) {
				if (nl <= startIndex || text[nl - 1] != '\r') return false
				seen = true
				nl = text.indexOf('\n', nl + 1)
			}
			return seen
		}

		// The level of a heading line (stars followed by a space, as org-outline-regexp has it), or 0.
		fun headingLevel(text: String): Int {
			var n = 0
			while (n < text.length && text[n] == '*') n++
			return if (n > 0 && n < text.length && text[n] == ' ') n else 0
		}

		// A line that Org counts as empty: spaces and tabs alone.
		internal fun isBlank(text: String): Boolean = text.all { isBlankChar(it) }

		// The separators of Emacs's split-string by default.
		private val SPLIT = Regex("[ \\f\\t\\n\\r\\x0B]+")

		// The words of a keyword line's value, as split-string w/ its default separators gives them.
		internal fun words(text: String): List<String> = text.split(SPLIT).filter { it.isNotEmpty() }

		// A space or a tab: the blanks Org skips and trims ("[ \t]").
		internal fun isBlankChar(c: Char): Boolean = c == ' ' || c == '\t'

		// The last line in [from, to) that is not blank, or from - 1 when all are.
		internal fun lastNonBlank(lines: List<Line>, from: Int, to: Int): Int {
			var i = to - 1
			while (i >= from && isBlank(lines[i].text)) i--
			return i
		}

		// The index where the run of spaces and tabs that ends at [end] begins, no lower than [floor]:
		// Emacs's skip-chars-backward " \t".
		internal fun blankStart(text: String, end: Int, floor: Int = 0): Int {
			var i = end
			while (i > floor && isBlankChar(text[i - 1])) i--
			return i
		}
	}
}

// A property line of a drawer: its line index, key, and value.
data class PropertyLine(val index: Int, val key: String, val value: String)

// The layout of one heading's section, per DESIGN.md section 3: the heading line, an optional planning
// line right after it, an optional property drawer right after that, then the body, the section text
// after any further drawers (a LOGBOOK, say), as Org holds it. [stampEnd] ends the body's leading stamp
// lines, each of which holds one active timestamp and naught else (DESIGN.md section 3, Events); they
// stay part of the body. All indices point into the line list from which the section was read.
class Section private constructor(
	val start: Int,
	val end: Int,
	val planningLine: Int?,
	val drawerStart: Int?,
	val drawerEnd: Int?,
	val metaEnd: Int,
	val bodyStart: Int,
	val stampEnd: Int,
	val bodyEnd: Int,
) {
	// Every property line of the drawer.
	fun properties(lines: List<Line>): List<PropertyLine> {
		val from = drawerStart ?: return emptyList()
		val to = drawerEnd ?: return emptyList()
		return (from + 1 until to).mapNotNull { i ->
			PROPERTY_LINE.matchEntire(lines[i].text)?.let { PropertyLine(i, it.groupValues[1], it.groupValues[2]) }
		}
	}

	// The first property line w/ this key (Org compares keys w/o regard to case), or null.
	fun property(lines: List<Line>, key: String): PropertyLine? = properties(lines).firstOrNull { it.key.equals(key, ignoreCase = true) }

	// The planning line, parsed; Planning.NONE w/o one.
	fun planning(lines: List<Line>): Planning = planningLine?.let { Planning.parse(lines[it].text) } ?: Planning.NONE

	// The stamps of the leading stamp lines.
	fun stamps(lines: List<Line>): List<Timestamp> = (bodyStart until stampEnd).mapNotNull { stampOf(lines[it].text) }

	// True when the leading stamp lines make an event, whose form shows the rest of the body as text.
	fun isEvent(lines: List<Line>): Boolean = OrgFile.eventStamps(stamps(lines)) != null

	// The body text as written.
	fun body(lines: List<Line>): String = text(lines, bodyStart)

	// The body after the leading stamp lines.
	fun rest(lines: List<Line>): String = text(lines, stampEnd)

	private fun text(lines: List<Line>, from: Int): String = (from until bodyEnd).joinToString("\n") { lines[it].text }

	companion object {
		internal val PLANNING_LINE = Regex("^[ \\t]*(?:${PlanKey.ALTERNATION}):")
		internal val DRAWER = Regex("[ \\t]*:[\\w-]+:[ \\t]*")
		private val PROPERTY_LINE = Regex("[ \\t]*:(\\S+?):(?:[ \\t]+(.*?))?[ \\t]*", RegexOption.DOT_MATCHES_ALL)

		private fun firstNonBlank(text: String): Int {
			var i = 0
			while (i < text.length && OrgDocument.isBlankChar(text[i])) i++
			return i
		}

		private fun equalsTrimmed(text: String, target: String): Boolean {
			val start = firstNonBlank(text)
			val end = OrgDocument.blankStart(text, text.length, start)
			return end - start == target.length && text.regionMatches(start, target, 0, target.length, ignoreCase = true)
		}

		internal fun isEndLine(text: String): Boolean = equalsTrimmed(text, ":END:")

		private fun isPropertiesLine(text: String): Boolean = equalsTrimmed(text, ":PROPERTIES:")

		internal fun isDrawerLine(text: String): Boolean {
			val p = firstNonBlank(text)
			return p < text.length && text[p] == ':' && DRAWER.matches(text)
		}

		private fun isPlanningLine(text: String): Boolean {
			val p = firstNonBlank(text)
			if (p >= text.length) return false
			val c = text[p]
			if (c != 'C' && c != 'D' && c != 'S') return false
			return PLANNING_LINE.containsMatchIn(text) && PlanKey.ANY.containsMatchIn(text)
		}

		// The stamp of a line that holds one active timestamp and naught else, or null.
		fun stampOf(text: String): Timestamp? {
			val p = firstNonBlank(text)
			if (p >= text.length || text[p] != '<') return null
			val end = OrgDocument.blankStart(text, text.length, p)
			if (end - p < 12 || text[end - 1] != '>') return null
			return Timestamp.parse(if (p == 0 && end == text.length) text else text.substring(p, end))?.takeIf { it.active }
		}

		// Read the section of the heading at line [start].
		fun of(lines: List<Line>, start: Int): Section {
			var end = start + 1
			while (end < lines.size && OrgDocument.headingLevel(lines[end].text) == 0) end++
			return of(lines, start, end)
		}

		// Read the section of the heading at line [start] when its [end] is already known.
		fun of(lines: List<Line>, start: Int, end: Int): Section {
			var i = start + 1
			var planning: Int? = null
			if (i < end && isPlanningLine(lines[i].text)) {
				planning = i
				i++
			}
			var drawerStart: Int? = null
			var drawerEnd: Int? = null
			if (i < end && isPropertiesLine(lines[i].text)) {
				val close = closeOf(lines, i, end)
				if (close != null) {
					drawerStart = i
					drawerEnd = close
					i = close + 1
				}
			}
			val metaEnd = i
			val bodyStart = skipDrawers(lines, metaEnd, end)
			val bodyEnd = maxOf(bodyStart, OrgDocument.lastNonBlank(lines, bodyStart, end) + 1)
			var stampEnd = bodyStart
			while (stampEnd < bodyEnd && stampOf(lines[stampEnd].text) != null) stampEnd++
			return Section(start, end, planning, drawerStart, drawerEnd, metaEnd, bodyStart, stampEnd, bodyEnd)
		}

		// The :END: line that closes the drawer opened at [open], within the section.
		private fun closeOf(lines: List<Line>, open: Int, end: Int): Int? {
			for (j in open + 1 until end) if (isEndLine(lines[j].text)) return j
			return null
		}

		private fun skipDrawers(lines: List<Line>, from: Int, end: Int): Int {
			var i = from
			while (i < end && isDrawerLine(lines[i].text) && !isEndLine(lines[i].text)) {
				val close = closeOf(lines, i, end) ?: break
				i = close + 1
			}
			return i
		}
	}
}
