package com.rearman.orgpalm.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class DiarySexpTest {
	@Test
	fun entryEqualityHoldsWithDiarySexps() {
		val text = "* Birthday\n%%(org-anniversary 2000 11 23) %d%s birthday\n"
		val a = OrgFile.parse("a.org", text).entries.single()
		val b = OrgFile.parse("a.org", text).entries.single()
		assertEquals(a, b)
		assertEquals(a.hashCode(), b.hashCode())
	}

	@Test
	fun diaryFloatRejectsOutOfBoundsArguments() {
		assertNull(DiarySexp.parse("diary-float t 3 0"))
		assertNull(DiarySexp.parse("diary-float t 3 999999"))
		assertNull(DiarySexp.parse("diary-float t 3 -2147483648"))
		assertNull(DiarySexp.parse("diary-float t 3 1 32"))
		assertNull(DiarySexp.parse("diary-float t 7 1"))
	}

	@Test
	fun diaryCyclicClosedFormDatesAndOrdinalText() {
		val sexp = DiarySexp.parse("diary-cyclic 7 11 23 2026")!!.withEntry("Cycle %d (%s)")
		val from = LocalDate.of(2026, 11, 20)
		val to = LocalDate.of(2026, 12, 10)
		assertEquals(
			listOf(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 7)),
			sexp.dates(from, to),
		)
		assertEquals("Cycle 1 (st)", sexp.text(LocalDate.of(2026, 11, 30)))
	}

	@Test
	fun diaryBlockClosedFormDates() {
		val sexp = DiarySexp.parse("diary-block 11 23 2026 11 25 2026")!!
		assertEquals(
			listOf(LocalDate.of(2026, 11, 24), LocalDate.of(2026, 11, 25)),
			sexp.dates(LocalDate.of(2026, 11, 24), LocalDate.of(2026, 11, 30)),
		)
	}
}
