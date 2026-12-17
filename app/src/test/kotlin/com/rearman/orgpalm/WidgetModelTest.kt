package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.OrgSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
	fun dayUntimedAndHourRowsSpanMultiHourEventsAndExcludeTodos() {
		val today = LocalDate.of(2026, 12, 17)
		val text = """
			* Workshop
			<2026-12-17 Thu 09:00-11:00>
			* All-day offsite
			<2026-12-17 Thu>
			* TODO Buy milk
			SCHEDULED: <2026-12-17 Thu>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("cal.org", text, OrgSettings.STARTING)
		val files = listOf("content://cal" to file)

		val untimed = WidgetModel.dayUntimed(files, today, today)
		assertEquals(1, untimed.size)
		assertEquals("All-day offsite", untimed[0].title)
		assertNull(untimed[0].timeText)

		val hours = WidgetModel.dayHourRows(files, today, today)
		assertEquals(24, hours.size)
		assertEquals("09:00", hours[9].label)
		assertEquals(1, hours[9].slots.size)
		assertTrue(hours[9].slots[0].isStart)
		assertEquals("Workshop", hours[9].slots[0].entry.title)
		assertEquals(1, hours[10].slots.size)
		assertFalse(hours[10].slots[0].isStart)
		assertTrue(hours[11].slots.isEmpty())
	}

	@Test
	fun weekHourRowsPlaceEventsInMatchingDayColumns() {
		val today = LocalDate.of(2026, 12, 17) // Thursday; week is Sun Dec 13 .. Sat Dec 19
		val text = """
			* Monday holiday
			<2026-12-14 Mon>
			* Monday sync
			<2026-12-14 Mon 10:00>
			* Thursday demo
			<2026-12-17 Thu 14:00-16:00>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("cal.org", text, OrgSettings.STARTING)
		val files = listOf("content://cal" to file)

		val days = WidgetModel.weekDays(files, today, today)
		assertEquals(7, days.size)
		assertEquals(listOf("Monday holiday"), days[1].untimed.map { it.title })

		val hours = WidgetModel.weekHourRows(files, today, today)
		assertEquals(24, hours.size)
		assertEquals("10:00", hours[10].label)
		val monSlot = hours[10].cells[1].slot
		assertNotNull(monSlot)
		assertTrue(monSlot!!.isStart)
		assertEquals("Monday sync", monSlot.entry.title)
		assertNull(hours[10].cells[4].slot)

		val thu14 = hours[14].cells[4].slot
		val thu15 = hours[15].cells[4].slot
		assertNotNull(thu14)
		assertTrue(thu14!!.isStart)
		assertEquals("Thursday demo", thu14.entry.title)
		assertNotNull(thu15)
		assertFalse(thu15!!.isStart)
		assertNull(hours[16].cells[4].slot)
		assertTrue(hours[14].cells[4].isToday)
	}

	@Test
	fun monthWeeksBuildSevenDayRowsWithTitles() {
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
		assertEquals(listOf("Event A", "Event B"), todayCell.titles)
	}
}
