package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.OrgSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WidgetModelTest {
	@Test
	fun parseLevelFallsBackToDay() {
		assertEquals(Level.DAY, WidgetModel.parseLevel(null))
		assertEquals(Level.DAY, WidgetModel.parseLevel("AGENDA"))
		assertEquals(Level.DAY, WidgetModel.parseLevel("DAY"))
		assertEquals(Level.WEEK, WidgetModel.parseLevel("WEEK"))
		assertEquals(Level.MONTH, WidgetModel.parseLevel("MONTH"))
	}

	@Test
	fun focusDateAppliesOffsetPerLevel() {
		val today = LocalDate.of(2026, 12, 17)
		assertEquals(LocalDate.of(2026, 12, 18), WidgetModel.focusDate(Level.DAY, today, 1))
		assertEquals(LocalDate.of(2026, 12, 10), WidgetModel.focusDate(Level.WEEK, today, -1))
		assertEquals(LocalDate.of(2027, 1, 17), WidgetModel.focusDate(Level.MONTH, today, 1))
	}

	@Test
	fun dayItemsIncludeCalendarEventsAndExcludeTodos() {
		val today = LocalDate.of(2026, 12, 17)
		val text = """
			* Standup
			<2026-12-17 Thu 09:00-09:30>
			* All-day offsite
			<2026-12-17 Thu>
			* TODO Buy milk
			SCHEDULED: <2026-12-17 Thu>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("cal.org", text, OrgSettings.STARTING)
		val items = WidgetModel.dayItems(listOf("content://cal" to file), today, today)
		assertEquals(2, items.size)
		assertEquals("Standup", items[0].title)
		assertEquals("09:00–09:30", items[0].timeText)
		assertTrue(items[0].timed)
		assertEquals("content://cal", items[0].uri)
		assertEquals("All-day offsite", items[1].title)
		assertNull(items[1].timeText)
		assertFalse(items[1].timed)
	}

	@Test
	fun weekItemsIncludeAllSevenDayHeadersAndEntries() {
		val today = LocalDate.of(2026, 12, 17) // Thursday; week is Sun Dec 13 .. Sat Dec 19
		val text = """
			* Monday sync
			<2026-12-14 Mon 10:00>
			* Thursday demo
			<2026-12-17 Thu 14:00>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("cal.org", text, OrgSettings.STARTING)
		val items = WidgetModel.weekItems(listOf("content://cal" to file), today, today)
		val headers = items.filterIsInstance<WidgetListItem.DayHeader>()
		val entries = items.filterIsInstance<WidgetListItem.EntryRow>()
		assertEquals(7, headers.size)
		assertEquals(LocalDate.of(2026, 12, 13), headers.first().date)
		assertEquals(LocalDate.of(2026, 12, 19), headers.last().date)
		assertEquals(1, headers.count { it.isToday })
		assertEquals(today, headers.single { it.isToday }.date)
		assertEquals(listOf("Monday sync", "Thursday demo"), entries.map { it.title })
	}

	@Test
	fun monthWeeksBuildSevenDayRowsWithSummaries() {
		val today = LocalDate.of(2026, 12, 17)
		val text = """
			* Event A
			<2026-12-17 Thu 09:00>
			* Event B
			<2026-12-17 Thu 11:00>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("cal.org", text, OrgSettings.STARTING)
		val weeks = WidgetModel.monthWeeks(listOf("content://cal" to file), today, today)
		assertTrue(weeks.size in 4..6)
		assertTrue(weeks.all { it.size == 7 })
		val todayCell = weeks.flatten().single { it.date == today }
		assertTrue(todayCell.inMonth)
		assertTrue(todayCell.isToday)
		assertEquals(2, todayCell.count)
		assertEquals("Event A +1", todayCell.summary)
	}
}
