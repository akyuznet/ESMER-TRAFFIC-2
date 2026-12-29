package com.rfsentinel.app.limits

import java.time.DayOfWeek
import java.time.LocalDate

/**
 * The NSW Department of Education's published school days. School zones run on every "notified school day, including
 * school development days" of government schools (whatever the school beside the zone does), and not on weekends,
 * public holidays or in the school holidays. Needed beside Transport for NSW's zone file ([SchoolZones]), whose term
 * dates stop at the end of the school year, start with the pupils (no development days) and skip no public holiday.
 *
 * Terms: https://education.nsw.gov.au/schooling/calendars/2026, .../2027 and (2028 to 2030)
 *   .../future-and-past-nsw-term-and-vacation-dates - read 29 Dec 2026.
 * Rule: https://education.nsw.gov.au/schooling/calendars/school-development-days and
 *   https://opendata.transport.nsw.gov.au/dataset/school-zone-timetables
 * Public holidays: https://www.nsw.gov.au/about-nsw/public-holidays (2026, 2027); 2028 to 2030 worked out from the
 *   standard days of the Public Holidays Act 2010.
 */
object SchoolCalendar {

    class Term(val from: LocalDate, val to: LocalDate)

    /** The first and last days this knows about: outside them, ask [SchoolZones]' own dates. */
    val FROM: LocalDate = LocalDate.of(2026, 1, 1)
    val UNTIL: LocalDate = LocalDate.of(2031, 1, 27) // the last day of the 2030-31 summer holidays (Eastern division)

    /** Eastern division (nearly all of NSW), staff development days included. */
    private val EASTERN = terms(
        "2026-01-27 2026-04-02", "2026-04-20 2026-07-03", "2026-07-20 2026-09-25", "2026-10-12 2026-12-17",
        "2027-01-28 2027-04-09", "2027-04-27 2027-07-02", "2027-07-19 2027-09-24", "2027-10-11 2027-12-20",
        "2028-01-31 2028-04-07", "2028-04-24 2028-07-07", "2028-07-24 2028-09-29", "2028-10-16 2028-12-21",
        "2029-01-29 2029-04-13", "2029-04-30 2029-07-06", "2029-07-23 2029-09-28", "2029-10-15 2029-12-20",
        "2030-01-31 2030-04-12", "2030-04-29 2030-07-05", "2030-07-22 2030-09-27", "2030-10-14 2030-12-19",
    )

    /** Western division (the far west): the same, but for a later start to each year. */
    private val WESTERN = (EASTERN.filter { it.from.monthValue != 1 } +
        terms("2026-02-03 2026-04-02", "2027-02-04 2027-04-09", "2028-02-07 2028-04-07", "2029-02-05 2029-04-13", "2030-02-07 2030-04-12"))
        .sortedBy { it.from }

    /** The public holidays that fall on a weekday inside a term. */
    private val PUBLIC_HOLIDAYS = setOf(
        "2026-04-27", "2026-06-08", // Anzac Day (additional day), King's Birthday
        "2027-03-26", "2027-03-29", "2027-06-14", // Good Friday, Easter Monday, King's Birthday
        "2028-04-25", "2028-06-12", // Anzac Day, King's Birthday
        "2029-03-30", "2029-04-02", "2029-06-11", // Good Friday, Easter Monday, King's Birthday
        "2030-06-10", // King's Birthday
    ).mapTo(HashSet()) { LocalDate.parse(it) }

    private fun terms(vararg dates: String) = dates.map { d -> d.split(' ').let { Term(LocalDate.parse(it[0]), LocalDate.parse(it[1])) } }

    /** In date order. */
    fun terms(western: Boolean): List<Term> = if (western) WESTERN else EASTERN

    fun covers(day: LocalDate): Boolean = !day.isBefore(FROM) && !day.isAfter(UNTIL)

    fun weekend(day: LocalDate): Boolean = day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY

    fun publicHoliday(day: LocalDate): Boolean = day in PUBLIC_HOLIDAYS

    fun inTerm(day: LocalDate, western: Boolean): Boolean = terms(western).any { !day.isBefore(it.from) && !day.isAfter(it.to) }
}
