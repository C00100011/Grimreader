package com.vdelaar.mylibby.data

import com.vdelaar.mylibby.core.database.ReadingSessionEntity
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The year recap is on offer from 1 December through the end of January: in December it looks back on that year, in
 * January on the year that just ended. The secret menu can force it on or off.
 */
enum class RecapMode { AUTO, ON, OFF }

object RecapSeason {
    /** The year the recap looks back on at [today], or null outside the season. */
    fun yearFor(today: LocalDate): Int? = when (today.monthValue) {
        12 -> today.year
        1 -> today.year - 1
        else -> null
    }

    /** The year to recap now (null = no recap on offer), given what the secret menu says. */
    fun resolve(mode: RecapMode, today: LocalDate): Int? = when (mode) {
        RecapMode.OFF -> null
        RecapMode.ON -> yearFor(today) ?: today.year
        RecapMode.AUTO -> yearFor(today)
    }
}

/** The weekly "your recap is waiting" notification. */
object RecapNudge {
    const val VARIANTS = 2

    /**
     * The recap year to remind about, or null when no reminder should go out: only in the real season (never forced by
     * the secret menu), not when the menu hides the recap, not once that year's recap was opened and not when there is
     * nothing to look back on.
     */
    fun yearToRemind(today: LocalDate, mode: RecapMode, openedYear: Int, hasReading: Boolean): Int? {
        if (mode == RecapMode.OFF || !hasReading) return null
        val year = RecapSeason.yearFor(today) ?: return null
        return year.takeIf { openedYear < it }
    }

    /** Which of the wordings to use; it changes every week so the reminders do not read the same twice in a row. */
    fun variantFor(today: LocalDate): Int = today.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR) % VARIANTS
}

/** What the recap knows about a book; the title and author come from the sessions when the book is gone from the library. */
data class RecapBookInfo(
    val id: Long,
    val title: String,
    val authors: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val readStatus: String? = null,
    /** ISO time the book was last read; with [readStatus] READ it dates a finish the sessions did not see. */
    val lastReadTime: String? = null,
    val rating: Int? = null,
    val coverVersion: String? = null,
    val localCover: String? = null,
)

data class RecapBook(val info: RecapBookInfo, val seconds: Long, val sessions: Int, val finished: Boolean)

enum class DayPart { MORNING, AFTERNOON, EVENING, NIGHT }

enum class ReaderType { CONSISTENT, MARATHONER, EARLY_BIRD, DAYTIME, EVENING, NIGHT_OWL }

data class YearRecap(
    val year: Int,
    val totalSeconds: Long,
    val sessions: Int,
    val daysRead: Int,
    val longestStreak: Int,
    val longestSessionSeconds: Long,
    val listeningSeconds: Long,
    val pages: Long,
    val booksTouched: Int,
    val booksFinished: Int,
    val topBooks: List<RecapBook>,
    val topAuthor: Pair<String, Long>?,
    val topGenres: List<Pair<String, Long>>,
    /** Seconds per month, January first. */
    val monthSeconds: List<Long>,
    val busiestMonth: Int?,
    /** Seconds per weekday, Monday first. */
    val weekdaySeconds: List<Long>,
    val favouriteWeekday: DayOfWeek?,
    val dayPart: DayPart?,
    val readerType: ReaderType?,
    val bestRated: RecapBook?,
) {
    val isEmpty: Boolean get() = sessions == 0
    val minutes: Long get() = totalSeconds / 60
    val hours: Double get() = totalSeconds / 3600.0
}

object YearRecapCalculator {
    /** A session that ends at or past this percentage finished the book. */
    private const val FINISHED_PERCENT = 99f

    fun dayPartOf(hour: Int): DayPart = when (hour) {
        in 5..11 -> DayPart.MORNING
        in 12..17 -> DayPart.AFTERNOON
        in 18..22 -> DayPart.EVENING
        else -> DayPart.NIGHT
    }

    fun compute(
        year: Int,
        sessions: List<ReadingSessionEntity>,
        books: Map<Long, RecapBookInfo>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): YearRecap {
        val inYear = sessions.filter { s -> s.durationSeconds > 0 && Instant.ofEpochMilli(s.startTime).atZone(zone).year == year }
        val total = inYear.sumOf { it.durationSeconds.toLong() }

        val days = inYear.map { Instant.ofEpochMilli(it.startTime).atZone(zone).toLocalDate() }.toSortedSet()
        var longest = 0
        var run = 0
        var prev: LocalDate? = null
        for (d in days) {
            run = if (prev != null && prev.plusDays(1) == d) run + 1 else 1
            longest = maxOf(longest, run)
            prev = d
        }

        val byBook = inYear.groupBy { it.bookId }
        val recapBooks = byBook.map { (id, list) ->
            val known = books[id]
            val info = known ?: RecapBookInfo(id, list.maxBy { it.startTime }.bookTitle)
            val sawFinish = list.any { it.endProgress >= FINISHED_PERCENT }
            val markedRead = known?.readStatus == "READ" && known.lastReadTime?.let { yearOf(it, zone) } == year
            RecapBook(info.copy(title = info.title.ifBlank { list.first().bookTitle }), list.sumOf { it.durationSeconds.toLong() }, list.size, sawFinish || markedRead)
        }.sortedWith(compareByDescending<RecapBook> { it.seconds }.thenBy { it.info.title })

        // Books marked read this year that the sessions never saw (finished on a Kobo, say) still count as finished.
        val finishedElsewhere = books.values.count { b -> b.readStatus == "READ" && b.id !in byBook && b.lastReadTime?.let { yearOf(it, zone) } == year }

        val authorSeconds = HashMap<String, Long>()
        val genreSeconds = HashMap<String, Long>()
        for (b in recapBooks) {
            b.info.authors.filter { it.isNotBlank() }.distinct().forEach { authorSeconds.merge(it, b.seconds, Long::plus) }
            b.info.categories.filter { it.isNotBlank() }.distinct().forEach { genreSeconds.merge(it, b.seconds, Long::plus) }
        }
        val ranked = { m: Map<String, Long> -> m.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).map { it.key to it.value } }

        val months = LongArray(12)
        val weekdays = LongArray(7)
        val parts = HashMap<DayPart, Long>()
        for (s in inYear) {
            val t = Instant.ofEpochMilli(s.startTime).atZone(zone)
            months[t.monthValue - 1] += s.durationSeconds
            weekdays[t.dayOfWeek.value - 1] += s.durationSeconds
            parts.merge(dayPartOf(t.hour), s.durationSeconds.toLong(), Long::plus)
        }
        val dayPart = parts.maxByOrNull { it.value }?.key
        val avgSession = if (inYear.isEmpty()) 0L else total / inYear.size

        val type = when {
            inYear.isEmpty() -> null
            days.size >= 200 -> ReaderType.CONSISTENT
            avgSession >= 45 * 60 -> ReaderType.MARATHONER
            dayPart == DayPart.MORNING -> ReaderType.EARLY_BIRD
            dayPart == DayPart.AFTERNOON -> ReaderType.DAYTIME
            dayPart == DayPart.EVENING -> ReaderType.EVENING
            else -> ReaderType.NIGHT_OWL
        }

        return YearRecap(
            year = year,
            totalSeconds = total,
            sessions = inYear.size,
            daysRead = days.size,
            longestStreak = longest,
            longestSessionSeconds = inYear.maxOfOrNull { it.durationSeconds.toLong() } ?: 0L,
            listeningSeconds = inYear.filter { it.listening }.sumOf { it.durationSeconds.toLong() },
            pages = inYear.sumOf { it.pagesTurned.toLong() },
            booksTouched = recapBooks.size,
            booksFinished = recapBooks.count { it.finished } + finishedElsewhere,
            topBooks = recapBooks.take(5),
            topAuthor = ranked(authorSeconds).firstOrNull(),
            topGenres = ranked(genreSeconds).take(3),
            monthSeconds = months.toList(),
            busiestMonth = months.withIndex().maxByOrNull { it.value }?.takeIf { it.value > 0 }?.index?.plus(1),
            weekdaySeconds = weekdays.toList(),
            favouriteWeekday = weekdays.withIndex().maxByOrNull { it.value }?.takeIf { it.value > 0 }?.let { DayOfWeek.of(it.index + 1) },
            dayPart = dayPart,
            readerType = type,
            bestRated = recapBooks.filter { (it.info.rating ?: 0) > 0 }.maxWithOrNull(compareBy<RecapBook> { it.info.rating }.thenBy { it.seconds }),
        )
    }

    private fun yearOf(iso: String, zone: ZoneId): Int? =
        runCatching { Instant.parse(iso).atZone(zone).year }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(iso).year }.getOrNull()
            ?: runCatching { LocalDate.parse(iso.take(10)).year }.getOrNull()
}
