package com.sahl.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Locale

class DayGroupingTest {
    private val utc = ZoneOffset.UTC

    private fun millis(y: Int, m: Int, d: Int, h: Int = 12): Long =
        LocalDate.of(y, m, d).atTime(h, 0).toInstant(utc).toEpochMilli()

    private fun conv(id: Long, y: Int, m: Int, d: Int, h: Int = 12): Conversation =
        Conversation(
            threadId = id,
            address = "+9745555000$id",
            snippet = "Msg $id",
            date = millis(y, m, d, h),
            unread = 0,
            outgoing = false,
            name = "Contact $id",
            photo = null
        )

    @Test
    fun groupConsecutiveByDay_groupsSameDayAndPreservesOrder() {
        val items = listOf(
            conv(1, 2026, 12, 10, 9),   // pinned older conversation
            conv(2, 2026, 12, 16, 15),
            conv(3, 2026, 12, 16, 10),
            conv(4, 2026, 12, 15, 20)
        )
        val groups = DayGrouping.groupConsecutiveByDay(items, utc) { it.date }
        assertEquals(3, groups.size)
        assertEquals(LocalDate.of(2026, 12, 10), groups[0].day)
        assertEquals(listOf(1L), groups[0].items.map { it.threadId })

        assertEquals(LocalDate.of(2026, 12, 16), groups[1].day)
        assertEquals(listOf(2L, 3L), groups[1].items.map { it.threadId })

        assertEquals(LocalDate.of(2026, 12, 15), groups[2].day)
        assertEquals(listOf(4L), groups[2].items.map { it.threadId })
    }

    @Test
    fun computeCardPositions_marksFirstMiddleAndLastCorrectly() {
        val items = listOf(
            conv(1, 2026, 12, 16, 18),
            conv(2, 2026, 12, 16, 14),
            conv(3, 2026, 12, 16, 9),
            conv(4, 2026, 12, 15, 11)
        )
        val pos = DayGrouping.computeCardPositions(items, utc) { it.date }
        assertEquals(4, pos.size)

        assertTrue(pos[0].isFirstInGroup)
        assertFalse(pos[0].isLastInGroup)

        assertFalse(pos[1].isFirstInGroup)
        assertFalse(pos[1].isLastInGroup)

        assertFalse(pos[2].isFirstInGroup)
        assertTrue(pos[2].isLastInGroup)

        assertTrue(pos[3].isFirstInGroup)
        assertTrue(pos[3].isLastInGroup)
    }

    @Test
    fun compactHijri_formatsWithoutWeekdayDuplication() {
        val date = LocalDate.of(2026, 12, 16) // Wednesday -> 7 Rajab 1448
        val hijriEn = SahlDates.formatCompactHijri(date, Locale.ENGLISH)
        assertEquals("7 Rajab 1448", hijriEn)
        assertFalse(hijriEn.contains("Wed", ignoreCase = true))

        val hijriAr = SahlDates.formatCompactHijri(date, Locale("ar"))
        assertEquals("٧ رجب ١٤٤٨", hijriAr)
        val arWeekdays = listOf("الأحد", "الإثنين", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت")
        assertTrue(arWeekdays.none { hijriAr.contains(it) })
    }

    @Test
    fun dayPillLabel_combinesGregorianAndCompactHijriWithoutRepeatingWeekday() {
        val today = LocalDate.of(2026, 12, 16)
        val pillEn = SahlDates.formatDayPillLabel(
            date = today,
            today = today,
            todayLabel = "Today",
            yesterdayLabel = "Yesterday",
            locale = Locale.ENGLISH
        )
        assertEquals("Today · Wed, 16 Dec · 7 Rajab 1448", pillEn)
        assertEquals(1, Regex("\\bWed\\b").findAll(pillEn).count())

        val pastYear = LocalDate.of(2025, 12, 16)
        val pastPillEn = SahlDates.formatDayPillLabel(
            date = pastYear,
            today = today,
            todayLabel = "Today",
            yesterdayLabel = "Yesterday",
            locale = Locale.ENGLISH
        )
        assertTrue(pastPillEn.contains("2025"))
        assertTrue(pastPillEn.contains("1447"))
    }

    @Test
    fun hijriMonthRange_spansGregorianMonth() {
        val rangeEn = SahlDates.formatHijriMonthRange(YearMonth.of(2026, 12), Locale.ENGLISH)
        assertEquals("Jumada al-Thani – Rajab 1448", rangeEn)

        val rangeAr = SahlDates.formatHijriMonthRange(YearMonth.of(2026, 12), Locale("ar"))
        assertEquals("جمادى الآخرة – رجب ١٤٤٨", rangeAr)
    }

    @Test
    fun inboxCalendarIndex_aggregatesDaysAndFindsFirstPosition() {
        val list = listOf(
            conv(10, 2026, 12, 16, 14),
            conv(11, 2026, 12, 16, 10),
            conv(12, 2026, 12, 14, 18)
        )
        val extra = mapOf(
            LocalDate.of(2026, 12, 16) to setOf(10L, 99L), // 10L overlaps, 99L is new
            LocalDate.of(2026, 12, 1) to setOf(12L)
        )
        val counts = InboxCalendarIndex.buildDayCounts(list, extra, utc)
        assertEquals(3, counts[LocalDate.of(2026, 12, 16)])
        assertEquals(1, counts[LocalDate.of(2026, 12, 14)])
        assertEquals(1, counts[LocalDate.of(2026, 12, 1)])
        assertEquals(null, counts[LocalDate.of(2026, 12, 2)])

        assertEquals(0, InboxCalendarIndex.findFirstPositionForDay(list, LocalDate.of(2026, 12, 16), utc))
        assertEquals(2, InboxCalendarIndex.findFirstPositionForDay(list, LocalDate.of(2026, 12, 14), utc))
        assertEquals(-1, InboxCalendarIndex.findFirstPositionForDay(list, LocalDate.of(2026, 12, 1), utc))
    }

    @Test
    fun inboxCalendarIndex_includesMultiDaySenderOnEarlierMessageDays() {
        val conversations = listOf(
            conv(42, 2026, 12, 17, 16)
        )
        val extraMessageDays = mapOf(
            LocalDate.of(2026, 12, 10) to setOf(42L),
            LocalDate.of(2026, 12, 17) to setOf(42L)
        )
        val counts = InboxCalendarIndex.buildDayCounts(conversations, extraMessageDays, utc)
        assertEquals(1, counts[LocalDate.of(2026, 12, 10)])
        assertEquals(1, counts[LocalDate.of(2026, 12, 17)])
    }

    @Test
    fun threadCalendarIndex_countsDaysAndFindsLatestMessageDay() {
        val timestamps = listOf(
            millis(2026, 12, 10, 9),
            millis(2026, 12, 10, 14),
            millis(2026, 12, 15, 20),
            millis(2026, 12, 17, 8)
        )
        val counts = ThreadCalendarIndex.buildDayCounts(timestamps, utc)
        assertEquals(2, counts[LocalDate.of(2026, 12, 10)])
        assertEquals(1, counts[LocalDate.of(2026, 12, 15)])
        assertEquals(1, counts[LocalDate.of(2026, 12, 17)])
        assertEquals(null, counts[LocalDate.of(2026, 12, 16)])
        assertEquals(LocalDate.of(2026, 12, 17), ThreadCalendarIndex.latestMessageDay(counts))
        assertEquals(null, ThreadCalendarIndex.latestMessageDay(emptyMap()))
    }

    @Test
    fun threadCalendarIndex_findsFirstMessageAndDetectsPageBoundary() {
        val loaded = listOf(
            millis(2026, 12, 12, 10),
            millis(2026, 12, 12, 15),
            millis(2026, 12, 17, 9),
            millis(2026, 12, 17, 11)
        )
        assertEquals(0, ThreadCalendarIndex.findFirstPositionForDay(loaded, LocalDate.of(2026, 12, 12), utc) { it })
        assertEquals(2, ThreadCalendarIndex.findFirstPositionForDay(loaded, LocalDate.of(2026, 12, 17), utc) { it })
        assertEquals(-1, ThreadCalendarIndex.findFirstPositionForDay(loaded, LocalDate.of(2026, 12, 10), utc) { it })

        // With hasMoreOlder = true: missing day or index-0 boundary needs older page; mid-list match does not
        assertTrue(ThreadCalendarIndex.needsOlderPageForDay(loaded, LocalDate.of(2026, 12, 10), true, utc) { it })
        assertTrue(ThreadCalendarIndex.needsOlderPageForDay(loaded, LocalDate.of(2026, 12, 12), true, utc) { it })
        assertFalse(ThreadCalendarIndex.needsOlderPageForDay(loaded, LocalDate.of(2026, 12, 17), true, utc) { it })

        // With hasMoreOlder = false: never needs older page
        assertFalse(ThreadCalendarIndex.needsOlderPageForDay(loaded, LocalDate.of(2026, 12, 10), false, utc) { it })
        assertFalse(ThreadCalendarIndex.needsOlderPageForDay(loaded, LocalDate.of(2026, 12, 12), false, utc) { it })
    }
}
