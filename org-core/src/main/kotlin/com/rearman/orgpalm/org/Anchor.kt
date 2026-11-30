package com.rearman.orgpalm.org

// Where a heading stood when the app last read its file (DESIGN.md section 4 rule 3): the index of its
// heading line, the heading line, and the text of its section. Each save re-reads the file and finds
// the heading again w/ locate().
//
// [sectionText] is the heading's own section: the lines after the heading line up to its first child
// (or the next heading), joined by "\n" whatever their line endings. A change to a child or a sibling
// in Emacs then leaves the anchor good, while a change to the heading's own lines refuses the save.
//
// [copies] is the count of headings w/ the same heading line and section text when the app read the
// file. The search beyond the anchor's line index serves only a heading that had no copy, lest a save
// land on a twin of the heading that Emacs changed.
data class Anchor(val lineIndex: Int, val headingLine: String, val sectionText: String, val copies: Int = 1) {
	companion object {
		fun of(file: OrgFile, h: Heading): Anchor = of(file.document, h)

		fun of(doc: OrgDocument, h: Heading): Anchor {
			val line = doc.lines[h.start].text
			val text = sectionText(doc, h)
			val copies = doc.headings.count { doc.lines[it.start].text == line && sectionText(doc, it) == text }
			return Anchor(h.start, line, text, copies)
		}

		// O(N) anchor table built once per OrgFile so OrgFile.entries builds anchors without joining
		// each heading's section text twice.
		internal fun table(doc: OrgDocument): AnchorTable {
			val headings = doc.headings
			val texts = Array(headings.size) { "" }
			val counts = HashMap<Pair<String, String>, Int>(headings.size * 2)
			for (i in headings.indices) {
				val h = headings[i]
				val text = sectionText(doc, h)
				texts[i] = text
				val key = doc.lines[h.start].text to text
				counts[key] = (counts[key] ?: 0) + 1
			}
			return AnchorTable(texts, counts)
		}

		fun subtreeText(doc: OrgDocument, h: Heading): String =
			doc.lines.subList(h.start, h.subtreeEnd).joinToString("\n") { it.text }

		internal fun sectionText(doc: OrgDocument, h: Heading): String {
			val from = h.start + 1
			val to = h.end
			return when (to - from) {
				0 -> ""
				1 -> doc.lines[from].text
				else -> {
					var cap = to - from - 1
					for (i in from until to) cap += doc.lines[i].text.length
					val sb = StringBuilder(cap)
					for (i in from until to) {
						if (i > from) sb.append('\n')
						sb.append(doc.lines[i].text)
					}
					sb.toString()
				}
			}
		}
	}
}

internal class AnchorTable(
	private val sectionTexts: Array<String>,
	private val counts: Map<Pair<String, String>, Int>,
) {
	fun anchorAt(doc: OrgDocument, index: Int, h: Heading): Anchor {
		val line = doc.lines[h.start].text
		val text = sectionTexts[index]
		return Anchor(h.start, line, text, counts[line to text] ?: 1)
	}
}

// The heading of [file] that [anchor] names: the one at the anchor's line index when its heading line
// and section text are unchanged; else, for a heading that had no copy at the read, the one heading
// anywhere w/ that heading line and section text. Null for a conflict: no such heading, two or more, or
// a heading that had copies and left its line.
fun locate(file: OrgFile, anchor: Anchor): Heading? {
	val doc = file.document
	val headings = doc.headings
	val lines = doc.lines
	val idx = headings.binarySearchBy(anchor.lineIndex) { it.start }
	if (idx >= 0) {
		val atIndex = headings[idx]
		if (lines[atIndex.start].text == anchor.headingLine && Anchor.sectionText(doc, atIndex) == anchor.sectionText) {
			return atIndex
		}
	}
	if (anchor.copies != 1) return null
	var found: Heading? = null
	for (h in headings) {
		if (lines[h.start].text == anchor.headingLine && Anchor.sectionText(doc, h) == anchor.sectionText) {
			if (found != null) return null
			found = h
		}
	}
	return found
}
