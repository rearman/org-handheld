package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.OrgSettings
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class CalendarLayoutTest {
	@Test
	fun overlappingTimedRowsAssignDistinctLanes() {
		val day = LocalDate.of(2026, 11, 24)
		val text = """
			* A
			<2026-11-24 Tue 09:00-10:30>
			* B
			<2026-11-24 Tue 10:00-11:00>
			* C
			<2026-11-24 Tue 10:30-11:30>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("a.org", text, OrgSettings.STARTING)
		val rows = Agenda.days(listOf(file), day, day, day).single().rows
		assertEquals(listOf(0, 1, 0), CalendarLayout.timedLanes(rows))
	}

	@Test
	fun multiDaySpansClipToStretchAndAssignLanes() {
		val from = LocalDate.of(2026, 11, 23)
		val to = LocalDate.of(2026, 11, 29)
		val text = """
			* Outage
			<2026-11-22 Sun>--<2026-11-25 Wed>
			* Audit
			<2026-11-24 Tue>--<2026-11-26 Thu>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("a.org", text, OrgSettings.STARTING)
		val days = Agenda.days(listOf(file), from, to, from)
		val spans = CalendarLayout.spans(days)
		assertEquals(listOf(0 to 2, 1 to 3), spans.map { it.first to it.last })
		assertEquals(listOf(0, 1), CalendarLayout.spanLanes(spans))
	}

	@Test
	fun samePathFilesInDifferentFoldersDoNotCollideInSpans() {
		val from = LocalDate.of(2026, 11, 23)
		val to = LocalDate.of(2026, 11, 29)
		val textA = "* Trip A\n<2026-11-23 Mon>--<2026-11-25 Wed>\n"
		val textB = "* Trip B\n<2026-11-23 Mon>--<2026-11-25 Wed>\n"
		val fileA = OrgFile.parse("shared.org", textA, OrgSettings.STARTING)
		val fileB = OrgFile.parse("shared.org", textB, OrgSettings.STARTING)
		val days = Agenda.days(listOf(fileA, fileB), from, to, from)
		val spans = CalendarLayout.spans(days)
		assertEquals(2, spans.size)
		assertEquals(listOf("Trip A", "Trip B"), spans.map { it.row.title })
		assertEquals(listOf(0, 1), CalendarLayout.spanLanes(spans))
	}
}
