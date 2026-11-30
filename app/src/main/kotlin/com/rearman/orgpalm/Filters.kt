package com.rearman.orgpalm

import com.rearman.orgpalm.org.Entry
import com.rearman.orgpalm.org.OrgFile
import java.time.LocalDate

// One block of a saved filter, as one entry of a command in org-agenda-custom-commands gives it: the
// agenda of [span] days from today, or the entries that match [states], [tags], & [categories] (each
// empty set matching all), or, w/ [stuck], the stuck projects of org-stuck-projects. [allTodo] keeps
// to the entries in an open TODO state, as Org's alltodo block does. [byTag] sorts as tag-up,
// priority-down, effort-up, under a header per tag.
data class Block(
	val header: String,
	val span: Long = 0,
	val states: Set<String> = emptySet(),
	val tags: Set<String> = emptySet(),
	val categories: Set<String> = emptySet(),
	val stuck: Boolean = false,
	val byTag: Boolean = false,
	val allTodo: Boolean = false,
)

// A named filter: its blocks, one after another, as Org's agenda shows a composite command.
data class SavedFilter(val name: String, val blocks: List<Block>)

// A block's rows, each w/ the group it heads under (the tag of a byTag block, else null).
data class BlockRows(val block: Block, val rows: List<Pair<String?, AgendaRow>>)

object Filters {
	// The two commands of init.el's org-agenda-custom-commands.
	val STARTING = listOf(
		SavedFilter(
			"GTD Dashboard",
			listOf(
				Block("Today", span = 1),
				Block("inbox", tags = setOf("inbox")),
				Block("NEXT", states = setOf("NEXT")),
				Block("WAITING", states = setOf("WAITING")),
				Block("STUCK", stuck = true),
			),
		),
		SavedFilter("Contexts", listOf(Block("NEXT by CONTEXT", states = setOf("NEXT"), byTag = true))),
	)

	// The filters that the menu always offers, after Outline & before the saved ones; the editor
	// neither shows nor stores them.
	val BUILT_IN = listOf(
		SavedFilter("All TODOs", listOf(Block("All TODOs", allTodo = true))),
		SavedFilter("Stuck projects", listOf(Block("Stuck projects", stuck = true))),
	)

	// init.el's org-stuck-projects, '("+undertaking/-DONE-BELAYED" ("NEXT" "WAITING") nil ""): a
	// project is a heading tagged undertaking that is not in a done state (per file.keywords.done), &
	// it is stuck when no heading of its subtree, its own included, has TODO state NEXT or WAITING.
	private const val PROJECT_TAG = "undertaking"
	private val ACTIVE = setOf("NEXT", "WAITING")
	private val EFFORT_HM = Regex("""(\d+):(\d{2})""")
	private val EFFORT_UNIT = Regex("""(\d+(?:\.\d+)?)\s*(min|h|d|w|m|y)""")
	private val URGENCY_ORDER = compareByDescending<AgendaRow> { it.urgency }
	private val BY_TAG_ORDER = compareBy<Triple<String?, Int, AgendaRow>, String?>(nullsLast()) { it.first }
		.thenByDescending { it.third.priority }
		.thenBy { it.second }

	fun rows(block: Block, files: List<OrgFile>, today: LocalDate): BlockRows {
		if (block.span > 0) {
			val days = Agenda.days(files, today, today.plusDays(block.span - 1), today)
			return BlockRows(block, days.flatMap { d -> d.rows.map { null to it } })
		}
		val rows = ArrayList<AgendaRow>()
		if (block.stuck) {
			for (file in files) collectStuck(file, rows)
		} else {
			for (file in files) {
				for (e in file.entries) {
					if (!e.inAgenda) continue
					if (matches(block, e)) Agenda.priority(e, file).let { p -> rows.add(AgendaRow(file, e, null, p, p)) }
				}
			}
		}
		if (!block.byTag) {
			rows.sortWith(URGENCY_ORDER)
			return BlockRows(block, rows.map { null to it })
		}
		// Precompute tag & effort once per row instead of inside the O(N log N) comparator.
		val keyed = ArrayList<Triple<String?, Int, AgendaRow>>(rows.size)
		for (row in rows) keyed.add(Triple(lastTag(row.entry), effortMinutes(row.entry) ?: Int.MAX_VALUE, row))
		keyed.sortWith(BY_TAG_ORDER)
		return BlockRows(block, keyed.map { it.first to it.third })
	}

	// The tags view & todo list match: an open state if [Block.allTodo], a state among [Block.states],
	// a tag (own or inherited, as org-use-tag-inheritance gives it) among [Block.tags], & a category
	// among [Block.categories].
	private fun matches(block: Block, e: Entry): Boolean =
		(!block.allTodo || e.open) &&
			(block.states.isEmpty() || e.state in block.states) &&
			(block.tags.isEmpty() || hasAnyTag(e, block.tags)) &&
			(block.categories.isEmpty() || e.category in block.categories)

	private fun hasTag(e: Entry, tag: String): Boolean = tag in e.tags || tag in e.inheritedTags

	private fun hasAnyTag(e: Entry, tags: Set<String>): Boolean =
		e.tags.any { it in tags } || e.inheritedTags.any { it in tags }

	// Single O(N) pass over [file.entries] collecting stuck projects in document order.
	private fun collectStuck(file: OrgFile, out: ArrayList<AgendaRow>) {
		val entries = file.entries
		val n = entries.size
		if (n == 0) return
		val openLevels = IntArray(n)
		val openIdx = IntArray(n)
		val isStuck = BooleanArray(n)
		var top = 0
		for (i in 0 until n) {
			val e = entries[i]
			val level = e.level
			while (top > 0 && openLevels[top - 1] >= level) top--
			if (e.state in ACTIVE) {
				for (k in 0 until top) isStuck[openIdx[k]] = false
				top = 0
			} else if (e.inAgenda && !e.done && hasTag(e, PROJECT_TAG)) {
				isStuck[i] = true
				openLevels[top] = level
				openIdx[top] = i
				top++
			}
		}
		for (i in 0 until n) {
			if (isStuck[i]) {
				val e = entries[i]
				val p = Agenda.priority(e, file)
				out.add(AgendaRow(file, e, null, p, p))
			}
		}
	}

	// The tag that org-cmp-tag compares: the last of the entry's tags, inherited ones first. Limit: Org
	// compares tags w/ the locale's collation (org-string<); plain string order serves here, & a
	// java.text.Collator is the upgrade.
	private fun lastTag(e: Entry): String? = e.tags.lastOrNull() ?: e.inheritedTags.lastOrNull()

	// The Effort property in minutes, as org-duration-to-minutes reads "H:MM", a bare number of
	// minutes, or a number & unit ("1h", "30min", "2d"); none sorts as high, as
	// org-agenda-sort-noeffort-is-high gives it.
	fun effortMinutes(e: Entry): Int? {
		val v = e.property("Effort")?.trim() ?: return null
		EFFORT_HM.matchEntire(v)?.let {
			val hours = it.groupValues[1].toIntOrNull() ?: return null
			val mins = it.groupValues[2].toIntOrNull() ?: return null
			return hours * 60 + mins
		}
		v.toIntOrNull()?.let { return it }
		var total = 0.0
		var any = false
		for (m in EFFORT_UNIT.findAll(v)) {
			val n = m.groupValues[1].toDoubleOrNull() ?: continue
			total += n * when (m.groupValues[2]) {
				"min" -> 1
				"h" -> 60
				"d" -> 1440
				"w" -> 10080
				"m" -> 43200
				else -> 525960
			}
			any = true
		}
		return if (any && total <= Int.MAX_VALUE) total.toInt() else null
	}
}
