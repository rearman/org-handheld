package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.OrgSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class AgendaTest {
	// Today's untimed rows sort by Org's urgency: priority first (1000 a step), then a SCHEDULED line
	// (99 + days since), a missed deadline (its days overdue), a plain stamp (naught), & a coming
	// deadline (less its days to go).
	@Test
	fun todaySortsByUrgency() {
		val today = LocalDate.of(2026, 11, 24)
		val text = """
			* TODO Coming deadline
			DEADLINE: <2026-11-29 Sun>
			* Plain stamp
			<2026-11-24 Tue>
			* TODO Missed deadline
			DEADLINE: <2026-11-21 Sat>
			* TODO Scheduled today
			SCHEDULED: <2026-11-24 Tue>
			* [#1] Urgent stamp
			<2026-11-24 Tue>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("a.org", text, OrgSettings.STARTING)
		val rows = Agenda.days(listOf(file), today, today, today).single().rows
		assertEquals(
			listOf("Urgent stamp", "Scheduled today", "Missed deadline", "Plain stamp", "Coming deadline"),
			rows.map { it.entry.title },
		)
	}

	@Test
	fun sameDayTimedRangeShowsTimeOnAgenda() {
		val day = LocalDate.of(2026, 11, 30)
		val text = "* Review\n<2026-11-30 Mon 13:00>--<2026-11-30 Mon 15:00>\n"
		val file = OrgFile.parse("a.org", text, OrgSettings.STARTING)
		val row = Agenda.days(listOf(file), day, day, day).single().rows.single()
		assertEquals(LocalTime.of(13, 0), row.time)
		assertEquals(LocalTime.of(15, 0), row.end)
	}

	@Test
	fun singlePassPopulatesLeadersEarlyFlagSexpTextAndSkipsArchived() {
		val today = LocalDate.of(2026, 11, 24)
		val text = """
			* TODO Early deadline
			DEADLINE: <2026-11-27 Fri>
			* TODO Overdue sched
			SCHEDULED: <2026-11-22 Sun 09:00>
			* Timed meeting
			<2026-11-24 Tue 08:30-09:30>
			* Birthday
			%%(diary-anniversary 11 24 2000) Turning %d
			* COMMENT Ignored
			<2026-11-24 Tue 07:00>
			* Archived :ARCHIVE:
			<2026-11-24 Tue 07:30>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("a.org", text, OrgSettings.STARTING)
		val days = Agenda.days(listOf(file), today, today.plusDays(3), today)
		assertEquals(4, days.size)

		val todayRows = days[0].rows
		assertEquals(listOf("Timed meeting", "Overdue sched", "Birthday", "Early deadline"), todayRows.map { it.entry.title })
		assertEquals(LocalTime.of(8, 30), todayRows[0].time)
		assertEquals(LocalTime.of(9, 30), todayRows[0].end)
		assertEquals(listOf("Sched.2x:"), todayRows[1].leaders)
		assertEquals(null, todayRows[1].time)
		assertEquals("Turning 26", todayRows[2].title)
		assertTrue(todayRows[3].early)
		assertEquals(listOf("In 3 d.:"), todayRows[3].leaders)

		val deadlineDay = days[3].rows.single()
		assertEquals("Early deadline", deadlineDay.entry.title)
		assertFalse(deadlineDay.early)
		assertEquals(listOf("Deadline:"), deadlineDay.leaders)
	}
}
