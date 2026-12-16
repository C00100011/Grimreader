package com.vdelaar.mylibby.data

import com.vdelaar.mylibby.core.database.ReadingSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class YearRecapTest {
    private val utc: ZoneId = ZoneOffset.UTC

    private fun session(
        day: String, hour: Int = 20, seconds: Int = 1800, book: Long = 1, title: String = "Book $book",
        start: Float = 0f, end: Float = 10f, listening: Boolean = false, pages: Int = 10,
    ): ReadingSessionEntity {
        val t = LocalDateTime.parse("${day}T%02d:00:00".format(hour)).toInstant(ZoneOffset.UTC).toEpochMilli()
        return ReadingSessionEntity(
            bookId = book, bookTitle = title, bookType = "EPUB", startTime = t, endTime = t + seconds * 1000L, durationSeconds = seconds,
            startProgress = start, endProgress = end, startCfi = null, endCfi = null, bytesRead = 0, pagesTurned = pages, localDate = day, listening = listening,
        )
    }

    private fun recap(year: Int, vararg s: ReadingSessionEntity, books: Map<Long, RecapBookInfo> = emptyMap()) =
        YearRecapCalculator.compute(year, s.toList(), books, utc)

    // --- the season ---

    @Test fun `december recaps the current year and january the year before`() {
        assertEquals(2026, RecapSeason.yearFor(LocalDate.of(2026, 12, 1)))
        assertEquals(2026, RecapSeason.yearFor(LocalDate.of(2026, 12, 31)))
        assertEquals(2026, RecapSeason.yearFor(LocalDate.of(2027, 1, 1)))
        assertEquals(2026, RecapSeason.yearFor(LocalDate.of(2027, 1, 31)))
    }

    @Test fun `no recap from february through november`() {
        for (m in 2..11) assertNull("month $m", RecapSeason.yearFor(LocalDate.of(2026, m, 15)))
    }

    @Test fun `auto follows the season, off hides, on always offers a recap`() {
        val july = LocalDate.of(2026, 7, 4)
        assertNull(RecapSeason.resolve(RecapMode.AUTO, july))
        assertNull(RecapSeason.resolve(RecapMode.OFF, LocalDate.of(2026, 12, 20)))
        assertEquals(2026, RecapSeason.resolve(RecapMode.AUTO, LocalDate.of(2026, 12, 20)))
        // Always: the year that just ended in January, the running year at any other time.
        assertEquals(2026, RecapSeason.resolve(RecapMode.ON, LocalDate.of(2026, 3, 1)))
        assertEquals(2026, RecapSeason.resolve(RecapMode.ON, LocalDate.of(2026, 11, 9)))
        assertEquals(2025, RecapSeason.resolve(RecapMode.ON, LocalDate.of(2026, 1, 10)))
    }

    // --- totals ---

    @Test fun `only sessions of the year count`() {
        val r = recap(2026, session("2025-12-31"), session("2026-01-01"), session("2026-12-31"), session("2027-01-01"))
        assertEquals(2, r.sessions)
        assertEquals(3600, r.totalSeconds)
    }

    @Test fun `no sessions gives an empty recap`() {
        val r = recap(2026)
        assertTrue(r.isEmpty)
        assertNull(r.readerType)
        assertNull(r.busiestMonth)
        assertNull(r.favouriteWeekday)
        assertEquals(0, r.booksFinished)
    }

    @Test fun `days read count a day once and the longest streak is consecutive days`() {
        val r = recap(
            2026,
            session("2026-03-01"), session("2026-03-01", hour = 8), session("2026-03-02"), session("2026-03-03"),
            session("2026-03-10"), session("2026-03-11"),
        )
        assertEquals(5, r.daysRead)
        assertEquals(3, r.longestStreak)
    }

    @Test fun `a streak runs over the end of a month`() {
        val r = recap(2026, session("2026-01-31"), session("2026-02-01"), session("2026-02-02"))
        assertEquals(3, r.longestStreak)
    }

    @Test fun `longest session, pages and listening`() {
        val r = recap(2026, session("2026-02-01", seconds = 600, pages = 5), session("2026-02-02", seconds = 5400, pages = 40, listening = true))
        assertEquals(5400, r.longestSessionSeconds)
        assertEquals(45, r.pages)
        assertEquals(5400, r.listeningSeconds)
    }

    @Test fun `sessions without time are ignored`() {
        assertTrue(recap(2026, session("2026-02-01", seconds = 0)).isEmpty)
    }

    // --- books ---

    @Test fun `top books are ordered by time read`() {
        val r = recap(
            2026,
            session("2026-02-01", book = 1, seconds = 600), session("2026-02-02", book = 2, seconds = 3000),
            session("2026-02-03", book = 3, seconds = 1200), session("2026-02-04", book = 1, seconds = 700),
        )
        assertEquals(listOf(2L, 1L, 3L), r.topBooks.map { it.info.id })
        assertEquals(1300, r.topBooks[1].seconds)
        assertEquals(2, r.topBooks[1].sessions)
        assertEquals(3, r.booksTouched)
    }

    @Test fun `top books are capped at five`() {
        val r = recap(2026, *(1L..8L).map { session("2026-02-0${it}", book = it, seconds = 100 * it.toInt()) }.toTypedArray())
        assertEquals(5, r.topBooks.size)
        assertEquals(8, r.booksTouched)
        assertEquals(8L, r.topBooks.first().info.id)
    }

    @Test fun `title comes from the session when the book is not in the library`() {
        val r = recap(2026, session("2026-02-01", book = 7, title = "Gone Girl"))
        assertEquals("Gone Girl", r.topBooks.single().info.title)
    }

    @Test fun `a book reaching the end in the year is finished`() {
        val r = recap(2026, session("2026-02-01", book = 1, start = 80f, end = 100f), session("2026-02-02", book = 2, start = 0f, end = 40f))
        assertEquals(1, r.booksFinished)
        assertEquals(2, r.booksTouched)
    }

    @Test fun `a book marked read in the year counts, one marked read in another year does not`() {
        val books = mapOf(
            1L to RecapBookInfo(1, "A", readStatus = "READ", lastReadTime = "2026-05-02T10:00:00Z"),
            2L to RecapBookInfo(2, "B", readStatus = "READ", lastReadTime = "2024-05-02T10:00:00Z"),
        )
        val r = recap(2026, session("2026-05-01", book = 1, end = 50f), session("2026-05-01", book = 2, end = 50f), books = books)
        assertEquals(1, r.booksFinished)
    }

    @Test fun `a book finished elsewhere without sessions this year still counts`() {
        val books = mapOf(9L to RecapBookInfo(9, "Kobo book", readStatus = "READ", lastReadTime = "2026-08-01T00:00:00Z"))
        val r = recap(2026, session("2026-05-01", book = 1), books = books)
        assertEquals(1, r.booksFinished)
    }

    @Test fun `authors and genres add up the time of their books`() {
        val books = mapOf(
            1L to RecapBookInfo(1, "A", authors = listOf("Ann", "Bo"), categories = listOf("Fantasy", "Epic")),
            2L to RecapBookInfo(2, "B", authors = listOf("Bo"), categories = listOf("Fantasy")),
            3L to RecapBookInfo(3, "C", authors = listOf("Cy"), categories = listOf("Thriller")),
        )
        val r = recap(
            2026,
            session("2026-02-01", book = 1, seconds = 1000), session("2026-02-02", book = 2, seconds = 1000), session("2026-02-03", book = 3, seconds = 1500),
            books = books,
        )
        assertEquals("Bo" to 2000L, r.topAuthor)
        assertEquals(listOf("Fantasy", "Thriller", "Epic"), r.topGenres.map { it.first })
        assertEquals(2000L, r.topGenres.first().second)
    }

    @Test fun `best rated book is the highest rating, time breaks a tie`() {
        val books = mapOf(
            1L to RecapBookInfo(1, "A", rating = 8), 2L to RecapBookInfo(2, "B", rating = 10), 3L to RecapBookInfo(3, "C", rating = 10), 4L to RecapBookInfo(4, "D"),
        )
        val r = recap(
            2026,
            session("2026-02-01", book = 1, seconds = 5000), session("2026-02-02", book = 2, seconds = 100), session("2026-02-03", book = 3, seconds = 200), session("2026-02-04", book = 4, seconds = 9000),
            books = books,
        )
        assertEquals(3L, r.bestRated?.info?.id)
    }

    @Test fun `no rated book gives no best rated`() {
        assertNull(recap(2026, session("2026-02-01"), books = mapOf(1L to RecapBookInfo(1, "A"))).bestRated)
    }

    // --- rhythm ---

    @Test fun `busiest month and favourite weekday`() {
        // 2026-03-02 and 2026-03-09 are Mondays; 2026-05-05 is a Tuesday.
        val r = recap(2026, session("2026-03-02", seconds = 1000), session("2026-03-09", seconds = 1000), session("2026-05-05", seconds = 1500))
        assertEquals(3, r.busiestMonth)
        assertEquals(DayOfWeek.MONDAY, r.favouriteWeekday)
        assertEquals(2000L, r.monthSeconds[2])
        assertEquals(12, r.monthSeconds.size)
        assertEquals(7, r.weekdaySeconds.size)
    }

    @Test fun `parts of the day`() {
        assertEquals(DayPart.NIGHT, YearRecapCalculator.dayPartOf(0))
        assertEquals(DayPart.NIGHT, YearRecapCalculator.dayPartOf(4))
        assertEquals(DayPart.MORNING, YearRecapCalculator.dayPartOf(5))
        assertEquals(DayPart.MORNING, YearRecapCalculator.dayPartOf(11))
        assertEquals(DayPart.AFTERNOON, YearRecapCalculator.dayPartOf(12))
        assertEquals(DayPart.AFTERNOON, YearRecapCalculator.dayPartOf(17))
        assertEquals(DayPart.EVENING, YearRecapCalculator.dayPartOf(18))
        assertEquals(DayPart.EVENING, YearRecapCalculator.dayPartOf(22))
        assertEquals(DayPart.NIGHT, YearRecapCalculator.dayPartOf(23))
    }

    @Test fun `reader type follows the time of day`() {
        assertEquals(ReaderType.EARLY_BIRD, recap(2026, session("2026-02-01", hour = 7)).readerType)
        assertEquals(ReaderType.DAYTIME, recap(2026, session("2026-02-01", hour = 14)).readerType)
        assertEquals(ReaderType.EVENING, recap(2026, session("2026-02-01", hour = 20)).readerType)
        assertEquals(ReaderType.NIGHT_OWL, recap(2026, session("2026-02-01", hour = 1)).readerType)
    }

    @Test fun `long sittings make a marathoner, whatever the hour`() {
        assertEquals(ReaderType.MARATHONER, recap(2026, session("2026-02-01", hour = 7, seconds = 3 * 3600)).readerType)
    }

    @Test fun `reading on two hundred days makes a regular`() {
        val days = generateSequence(LocalDate.of(2026, 1, 1)) { it.plusDays(1) }.take(200).map { session(it.toString(), hour = 7, seconds = 900) }.toList()
        val r = YearRecapCalculator.compute(2026, days, emptyMap(), utc)
        assertEquals(200, r.daysRead)
        assertEquals(ReaderType.CONSISTENT, r.readerType)
    }

    @Test fun `the zone decides which day and year a late session belongs to`() {
        // 23:30 UTC on 31 December is already 1 January in Amsterdam.
        val s = session("2025-12-31", hour = 23, seconds = 600)
        assertTrue(YearRecapCalculator.compute(2026, listOf(s), emptyMap(), utc).isEmpty)
        assertFalse(YearRecapCalculator.compute(2026, listOf(s), emptyMap(), ZoneId.of("Europe/Amsterdam")).isEmpty)
    }

    // --- the weekly reminder ---

    @Test fun `reminds in december and january until the recap was opened`() {
        assertEquals(2026, RecapNudge.yearToRemind(LocalDate.of(2026, 12, 8), RecapMode.AUTO, 0, true))
        assertEquals(2026, RecapNudge.yearToRemind(LocalDate.of(2027, 1, 20), RecapMode.AUTO, 2025, true))
        assertNull(RecapNudge.yearToRemind(LocalDate.of(2026, 12, 8), RecapMode.AUTO, 2026, true))
        assertNull(RecapNudge.yearToRemind(LocalDate.of(2027, 1, 20), RecapMode.AUTO, 2026, true))
    }

    @Test fun `a recap opened last year does not silence this year`() {
        assertEquals(2027, RecapNudge.yearToRemind(LocalDate.of(2027, 12, 3), RecapMode.AUTO, 2026, true))
    }

    @Test fun `no reminder outside the season, even when the menu forces the recap on`() {
        assertNull(RecapNudge.yearToRemind(LocalDate.of(2026, 11, 30), RecapMode.AUTO, 0, true))
        assertNull(RecapNudge.yearToRemind(LocalDate.of(2027, 2, 1), RecapMode.AUTO, 0, true))
        assertNull(RecapNudge.yearToRemind(LocalDate.of(2026, 7, 1), RecapMode.ON, 0, true))
    }

    @Test fun `no reminder when the recap is hidden or there is nothing to look back on`() {
        assertNull(RecapNudge.yearToRemind(LocalDate.of(2026, 12, 8), RecapMode.OFF, 0, true))
        assertNull(RecapNudge.yearToRemind(LocalDate.of(2026, 12, 8), RecapMode.AUTO, 0, false))
        assertEquals(2026, RecapNudge.yearToRemind(LocalDate.of(2026, 12, 8), RecapMode.ON, 0, true))
    }

    @Test fun `the wording alternates from week to week`() {
        val a = RecapNudge.variantFor(LocalDate.of(2026, 12, 7))
        val b = RecapNudge.variantFor(LocalDate.of(2026, 12, 14))
        val c = RecapNudge.variantFor(LocalDate.of(2026, 12, 21))
        assertTrue(a != b)
        assertEquals(a, c)
        assertTrue(a in 0 until RecapNudge.VARIANTS)
    }
}
