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

	@Test
	fun diaryAnniversaryClosedFormDatesAndLeapDay() {
		val leap = DiarySexp.parse("org-anniversary 2020 2 29")!!
		assertEquals(
			listOf(
				LocalDate.of(2021, 3, 1),
				LocalDate.of(2022, 3, 1),
				LocalDate.of(2023, 3, 1),
				LocalDate.of(2024, 2, 29),
				LocalDate.of(2025, 3, 1),
			),
			leap.dates(LocalDate.of(2020, 1, 1), LocalDate.of(2025, 12, 31)),
		)
		val noYear = DiarySexp.parse("diary-anniversary 11 23 nil")!!
		assertEquals(
			listOf(LocalDate.of(2026, 11, 23), LocalDate.of(2027, 11, 23)),
			noYear.dates(LocalDate.of(2026, 11, 23), LocalDate.of(2027, 11, 23)),
		)
		val invalidDay = DiarySexp.parse("diary-anniversary 2 30 2020")!!
		assertEquals(emptyList<LocalDate>(), invalidDay.dates(LocalDate.of(2021, 1, 1), LocalDate.of(2025, 12, 31)))
	}

	@Test
	fun diaryFloatClosedFormDates() {
		val thanksgiving = DiarySexp.parse("diary-float 11 4 4")!!
		assertEquals(
			listOf(LocalDate.of(2026, 11, 26), LocalDate.of(2027, 11, 25)),
			thanksgiving.dates(LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31)),
		)
		val lastMonday = DiarySexp.parse("diary-float t 1 -1")!!
		assertEquals(
			listOf(LocalDate.of(2026, 1, 26), LocalDate.of(2026, 2, 23), LocalDate.of(2026, 3, 30)),
			lastMonday.dates(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31)),
		)
		val overflow = DiarySexp.parse("diary-float t 3 5 15")!!
		val from = LocalDate.of(2026, 1, 1)
		val to = LocalDate.of(2026, 6, 30)
		val expected = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.filter { overflow.matches(it) }.toList()
		assertEquals(expected, overflow.dates(from, to))
	}

	@Test
	fun lineSexpHandlesEscapedQuotes() {
		assertEquals(
			"diary-date 11 23 t \"a \\\" ) b\"" to "Note text",
			DiarySexp.lineSexp("""%%(diary-date 11 23 t "a \" ) b") Note text"""),
		)
		assertEquals(
			"diary-date 11 23 t \"escaped \\\\\"" to "After",
			DiarySexp.lineSexp("""&%%(diary-date 11 23 t "escaped \\") After"""),
		)
		assertNull(DiarySexp.lineSexp("Not a sexp"))
	}
}
