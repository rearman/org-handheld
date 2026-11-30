package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.OrgSettings
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class AlarmsTest {
	// Each entry w/ :APPT_WARNTIME: rings that many minutes ere its next timed occurrence after now; one
	// w/o the property, or w/o a time, rings never.
	@Test
	fun nextAlarmPerEntry() {
		val text = """
			* Compressor PM
			:PROPERTIES:
			:APPT_WARNTIME: 15
			:END:
			<2026-11-23 Mon 09:00 +1w>
			* Panel walkdown
			<2026-11-24 Tue 13:30>
			* All-day
			:PROPERTIES:
			:APPT_WARNTIME: 10
			:END:
			<2026-11-25 Wed>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("a.org", text, OrgSettings.STARTING)
		val alarms = Alarms.next(listOf(file), LocalDateTime.of(2026, 11, 23, 10, 0))
		assertEquals(listOf("Compressor PM" to LocalDateTime.of(2026, 11, 30, 8, 45)), alarms.map { it.title to it.at })
	}

	@Test
	fun duplicateHeadingsGetDistinctIdsAndDoneEntryGetsNoAlarm() {
		val text = """
			* Standup
			:PROPERTIES:
			:APPT_WARNTIME: 5
			:END:
			<2026-11-24 Tue 09:00>
			* Standup
			:PROPERTIES:
			:APPT_WARNTIME: 10
			:END:
			<2026-11-24 Tue 10:00>
			* DONE Finished meeting
			:PROPERTIES:
			:APPT_WARNTIME: 5
			:END:
			<2026-11-24 Tue 11:00>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("a.org", text, OrgSettings.STARTING)
		val alarms = Alarms.next(listOf(file), LocalDateTime.of(2026, 11, 24, 8, 0))
		assertEquals(2, alarms.size)
		assertEquals(2, alarms.map { it.id }.toSet().size)
	}

	@Test
	fun directTimedSourcesHandleMidnightRolloverRangesDelayAndArchived() {
		val text = """
			* Midnight miss
			:PROPERTIES:
			:APPT_WARNTIME: 15
			:END:
			<2026-11-24 Tue 00:05>
			* Midnight hit
			:PROPERTIES:
			:APPT_WARNTIME: 15
			:END:
			<2026-11-24 Tue 00:10>
			* Delayed sched
			SCHEDULED: <2026-11-24 Tue 09:00 +1w -2d>
			:PROPERTIES:
			:APPT_WARNTIME: 10
			:END:
			* Same-day range
			:PROPERTIES:
			:APPT_WARNTIME: 5
			:END:
			<2026-11-24 Tue 14:00>--<2026-11-24 Tue 15:00>
			* Multi-day range
			:PROPERTIES:
			:APPT_WARNTIME: 5
			:END:
			<2026-11-24 Tue 10:00>--<2026-11-25 Wed 11:00>
			* Archived :ARCHIVE:
			:PROPERTIES:
			:APPT_WARNTIME: 5
			:END:
			<2026-11-24 Tue 12:00>
		""".trimIndent() + "\n"
		val file = OrgFile.parse("a.org", text, OrgSettings.STARTING)
		val alarms = Alarms.next(listOf(file), LocalDateTime.of(2026, 11, 23, 23, 50))
		assertEquals(
			listOf(
				"Midnight hit" to LocalDateTime.of(2026, 11, 23, 23, 55),
				"Same-day range" to LocalDateTime.of(2026, 11, 24, 13, 55),
				"Delayed sched" to LocalDateTime.of(2026, 12, 1, 8, 50),
			),
			alarms.map { it.title to it.at },
		)
	}
}
