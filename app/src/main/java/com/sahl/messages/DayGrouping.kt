package com.sahl.messages

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.chrono.HijrahChronology
import java.time.chrono.HijrahDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoField
import java.util.Locale

/**
 * Pure date formatting and day-grouping utilities using standard java.time + HijrahChronology.
 */
object SahlDates {
    private val HIJRI_MONTHS_EN = arrayOf(
        "Muharram",
        "Safar",
        "Rabi' al-Awwal",
        "Rabi' al-Thani",
        "Jumada al-Awwal",
        "Jumada al-Thani",
        "Rajab",
        "Sha'ban",
        "Ramadan",
        "Shawwal",
        "Dhu al-Qi'dah",
        "Dhu al-Hijjah"
    )

    private val HIJRI_MONTHS_AR = arrayOf(
        "محرم",
        "صفر",
        "ربيع الأول",
        "ربيع الآخر",
        "جمادى الأولى",
        "جمادى الآخرة",
        "رجب",
        "شعبان",
        "رمضان",
        "شوال",
        "ذو القعدة",
        "ذو الحجة"
    )

    fun dayOf(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()

    fun hijriDate(date: LocalDate): HijrahDate = HijrahChronology.INSTANCE.date(date)

    /**
     * Formats a compact Hijri date (day, month name, year) without repeating the weekday name.
     * Example: "6 Rajab 1448" (EN) or "٦ رجب ١٤٤٨" (AR).
     */
    fun formatCompactHijri(date: LocalDate, locale: Locale): String {
        val h = hijriDate(date)
        val day = h.get(ChronoField.DAY_OF_MONTH)
        val monthIdx = (h.get(ChronoField.MONTH_OF_YEAR) - 1).coerceIn(0, 11)
        val year = h.get(ChronoField.YEAR)
        val isAr = locale.language.equals("ar", ignoreCase = true)
        val monthName = if (isAr) HIJRI_MONTHS_AR[monthIdx] else HIJRI_MONTHS_EN[monthIdx]
        val raw = "$day $monthName $year"
        return if (isAr) toArabicDigits(raw) else raw
    }

    /**
     * Formats the Hijri month/year range spanned by a Gregorian calendar month.
     */
    fun formatHijriMonthRange(yearMonth: YearMonth, locale: Locale): String {
        val start = hijriDate(yearMonth.atDay(1))
        val end = hijriDate(yearMonth.atEndOfMonth())
        val isAr = locale.language.equals("ar", ignoreCase = true)
        val months = if (isAr) HIJRI_MONTHS_AR else HIJRI_MONTHS_EN

        val m1 = (start.get(ChronoField.MONTH_OF_YEAR) - 1).coerceIn(0, 11)
        val y1 = start.get(ChronoField.YEAR)
        val m2 = (end.get(ChronoField.MONTH_OF_YEAR) - 1).coerceIn(0, 11)
        val y2 = end.get(ChronoField.YEAR)

        val raw = when {
            m1 == m2 && y1 == y2 -> "${months[m1]} $y1"
            y1 == y2 -> "${months[m1]} – ${months[m2]} $y1"
            else -> "${months[m1]} $y1 – ${months[m2]} $y2"
        }
        return if (isAr) toArabicDigits(raw) else raw
    }

    /**
     * Formats the Gregorian day/date portion of a day header pill.
     * Example: "Today · Wed, 16 Dec", "Yesterday · Tue, 15 Dec", "Mon, 14 Dec".
     */
    fun formatGregorianDayHeader(
        date: LocalDate,
        today: LocalDate,
        todayLabel: String,
        yesterdayLabel: String,
        locale: Locale
    ): String {
        val pattern = if (date.year == today.year) "EEE, d MMM" else "EEE, d MMM yyyy"
        val formatted = date.format(DateTimeFormatter.ofPattern(pattern, locale))
        return when (date) {
            today -> "$todayLabel · $formatted"
            today.minusDays(1) -> "$yesterdayLabel · $formatted"
            else -> formatted
        }
    }

    /**
     * Formats the combined sticky/inline day pill:
     * Gregorian day/date + compact Hijri date (without repeating weekday name in Hijri).
     */
    fun formatDayPillLabel(
        date: LocalDate,
        today: LocalDate,
        todayLabel: String,
        yesterdayLabel: String,
        locale: Locale
    ): String {
        val greg = formatGregorianDayHeader(date, today, todayLabel, yesterdayLabel, locale)
        val hijri = formatCompactHijri(date, locale)
        return "$greg · $hijri"
    }

    fun toArabicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            sb.append(if (ch in '0'..'9') ('٠' + (ch - '0')) else ch)
        }
        return sb.toString()
    }
}

data class DayGroup<T>(val day: LocalDate, val items: List<T>)

data class DayCardPosition(
    val day: LocalDate,
    val isFirstInGroup: Boolean,
    val isLastInGroup: Boolean
)

object DayGrouping {
    fun <T> groupConsecutiveByDay(
        items: List<T>,
        zone: ZoneId = ZoneId.systemDefault(),
        dateMillis: (T) -> Long
    ): List<DayGroup<T>> {
        if (items.isEmpty()) return emptyList()
        val groups = ArrayList<DayGroup<T>>()
        var currentDay: LocalDate? = null
        var currentItems = ArrayList<T>()
        for (item in items) {
            val d = SahlDates.dayOf(dateMillis(item), zone)
            if (currentDay == null || d != currentDay) {
                if (currentDay != null) {
                    groups.add(DayGroup(currentDay, currentItems))
                }
                currentDay = d
                currentItems = ArrayList()
            }
            currentItems.add(item)
        }
        if (currentDay != null) {
            groups.add(DayGroup(currentDay, currentItems))
        }
        return groups
    }

    fun <T> computeCardPositions(
        items: List<T>,
        zone: ZoneId = ZoneId.systemDefault(),
        dateMillis: (T) -> Long
    ): List<DayCardPosition> {
        if (items.isEmpty()) return emptyList()
        val days = items.map { SahlDates.dayOf(dateMillis(it), zone) }
        return List(items.size) { i ->
            val d = days[i]
            val first = i == 0 || days[i - 1] != d
            val last = i == days.lastIndex || days[i + 1] != d
            DayCardPosition(day = d, isFirstInGroup = first, isLastInGroup = last)
        }
    }
}

object InboxCalendarIndex {
    /**
     * Aggregates conversation counts per LocalDate across all conversations and optional
     * per-day thread IDs from message history.
     */
    fun buildDayCounts(
        conversations: List<Conversation>,
        extraMessageDays: Map<LocalDate, Set<Long>> = emptyMap(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Map<LocalDate, Int> {
        val perDayThreads = LinkedHashMap<LocalDate, LinkedHashSet<Long>>()
        for (cv in conversations) {
            val d = SahlDates.dayOf(cv.date, zone)
            perDayThreads.getOrPut(d) { LinkedHashSet() }.add(cv.threadId)
        }
        for ((day, tids) in extraMessageDays) {
            if (tids.isNotEmpty()) {
                perDayThreads.getOrPut(day) { LinkedHashSet() }.addAll(tids)
            }
        }
        return perDayThreads.mapValues { it.value.size }
    }

    /**
     * Finds the first index in [conversations] matching [targetDay], or -1 if absent.
     */
    fun findFirstPositionForDay(
        conversations: List<Conversation>,
        targetDay: LocalDate,
        zone: ZoneId = ZoneId.systemDefault()
    ): Int {
        for (i in conversations.indices) {
            if (SahlDates.dayOf(conversations[i].date, zone) == targetDay) return i
        }
        return -1
    }
}

object ThreadCalendarIndex {
    /**
     * Counts messages per LocalDate from a thread's message timestamps.
     */
    fun buildDayCounts(
        timestamps: Iterable<Long>,
        zone: ZoneId = ZoneId.systemDefault()
    ): Map<LocalDate, Int> {
        val counts = LinkedHashMap<LocalDate, Int>()
        for (ts in timestamps) {
            val d = SahlDates.dayOf(ts, zone)
            counts[d] = (counts[d] ?: 0) + 1
        }
        return counts
    }

    /**
     * Returns the most recent LocalDate that has at least one message, or null if empty.
     */
    fun latestMessageDay(dayCounts: Map<LocalDate, Int>): LocalDate? =
        dayCounts.keys.maxOrNull()

    /**
     * Finds the first (earliest) index in chronological [messages] matching [targetDay], or -1 if absent.
     */
    fun <T> findFirstPositionForDay(
        messages: List<T>,
        targetDay: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
        dateMillis: (T) -> Long
    ): Int {
        for (i in messages.indices) {
            if (SahlDates.dayOf(dateMillis(messages[i]), zone) == targetDay) return i
        }
        return -1
    }

    /**
     * Returns true when [hasMoreOlder] is true and either [targetDay] is not yet loaded or its
     * earliest loaded message is at index 0 (so older messages on [targetDay] may still exist).
     */
    fun <T> needsOlderPageForDay(
        messages: List<T>,
        targetDay: LocalDate,
        hasMoreOlder: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
        dateMillis: (T) -> Long
    ): Boolean {
        if (!hasMoreOlder) return false
        val idx = findFirstPositionForDay(messages, targetDay, zone, dateMillis)
        return idx <= 0
    }
}
