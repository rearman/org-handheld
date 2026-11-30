package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.OrgSettings
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class FiltersTest {
	private val today = LocalDate.of(2026, 11, 24)

	private fun titles(block: Block, text: String): List<String> =
		Filters.rows(block, listOf(OrgFile.parse("a.org", text, OrgSettings.STARTING)), today).rows.map { it.second.entry.title }

	// A project (tagged undertaking, not DONE or BELAYED) is stuck w/o a NEXT or WAITING heading in its
	// subtree, its own heading included, as org-stuck-projects in init.el gives it.
	@Test
	fun stuckProjectsLackANextOrWaitingHeading() {
		val text = """
			* Pump skid :undertaking:
			** TODO Order seals
			* Panel retrofit :undertaking:
			** NEXT Pull wire
			* WAITING Vendor quote :undertaking:
			* DONE Old job :undertaking:
			* BELAYED Shelved job :undertaking:
			* Plain heading
			** TODO Child
		""".trimIndent() + "\n"
		assertEquals(listOf("Pump skid"), titles(Block("STUCK", stuck = true), text))
	}

	// Contexts sorts by the last tag (none last), then priority, then effort (none as high), as
	// tag-up, priority-down, effort-up give it.
	@Test
	fun contextsSortByTagThenPriorityThenEffort() {
		val text = """
			* NEXT Untagged
			* NEXT Call slow :call:
			:PROPERTIES:
			:Effort: 1:30
			:END:
			* NEXT Call quick :call:
			:PROPERTIES:
			:Effort: 0:15
			:END:
			* NEXT [#1] Call urgent :call:
			* NEXT Buy fuses :errand:
			* TODO Not next :call:
		""".trimIndent() + "\n"
		assertEquals(
			listOf("Call urgent", "Call quick", "Call slow", "Buy fuses", "Untagged"),
			titles(Filters.STARTING[1].blocks.single(), text),
		)
	}

	@Test
	fun effortMinutesHandlesUnitsAndOverflow() {
		val text = """
			* A
			:PROPERTIES:
			:Effort: 2h 30min
			:END:
			* B
			:PROPERTIES:
			:Effort: 99999999999999999999:00
			:END:
		""".trimIndent() + "\n"
		val entries = OrgFile.parse("a.org", text, OrgSettings.STARTING).entries
		assertEquals(150, Filters.effortMinutes(entries[0]))
		assertEquals(null, Filters.effortMinutes(entries[1]))
	}

	@Test
	fun allTodoBlockMatchesOpenEntriesOnly() {
		val text = "* TODO Open\n* DONE Closed\n* Plain\n"
		assertEquals(listOf("Open"), titles(Block("All TODOs", allTodo = true), text))
	}

	@Test
	fun stuckRespectsCustomTodoKeywordsAndNestedProjects() {
		val custom = """
			#+TODO: OPEN | CLOSED
			* Custom project :undertaking:
			** NEXT step is a plain title, not a keyword
			** WAITING room note
		""".trimIndent() + "\n"
		assertEquals(listOf("Custom project"), titles(Block("STUCK", stuck = true), custom))

		val nested = """
			* Outer :undertaking:
			** Inner stuck :undertaking:
			*** TODO Do work
			** NEXT Sibling unblocks outer only
			* Outer2 :undertaking:
			** Inner active :undertaking:
			*** NEXT Unblocks both
		""".trimIndent() + "\n"
		assertEquals(listOf("Inner stuck"), titles(Block("STUCK", stuck = true), nested))
	}

	@Test
	fun inheritedTagsMatchFilterAndByTagLastTag() {
		val text = """
			* Parent :office:
			** NEXT Child without own tags
			** NEXT Child with own tag :call:
		""".trimIndent() + "\n"
		assertEquals(
			listOf("Parent", "Child without own tags", "Child with own tag"),
			titles(Block("office", tags = setOf("office")), text),
		)
		val byTag = Filters.rows(
			Block("By tag", states = setOf("NEXT"), byTag = true),
			listOf(OrgFile.parse("a.org", text, OrgSettings.STARTING)),
			today,
		).rows
		assertEquals(
			listOf("call" to "Child with own tag", "office" to "Child without own tags"),
			byTag.map { it.first to it.second.entry.title },
		)
	}
}
