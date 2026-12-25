package com.sahl.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SahlPrayerStateClientTest {
    @Test
    fun fallback_whenProviderAbsentOrThrows_usesSafeStandaloneDefaults() {
        val fromNull = SahlPrayerStateClient.queryWithFallback(fallbackIsFriday = false) { null }
        assertFalse(fromNull.available)
        assertFalse(fromNull.inPrayerWindow)
        assertFalse(fromNull.isFriday)
        assertTrue(fromNull.gentleRemembranceEnabled)

        val fromNullFriday = SahlPrayerStateClient.queryWithFallback(fallbackIsFriday = true) { null }
        assertFalse(fromNullFriday.available)
        assertTrue(fromNullFriday.isFriday)
        assertTrue(fromNullFriday.gentleRemembranceEnabled)

        val fromSecurity = SahlPrayerStateClient.queryWithFallback(fallbackIsFriday = false) {
            throw SecurityException("Permission denied")
        }
        assertFalse(fromSecurity.available)
        assertFalse(fromSecurity.inPrayerWindow)
        assertTrue(fromSecurity.gentleRemembranceEnabled)

        val fromError = SahlPrayerStateClient.queryWithFallback(fallbackIsFriday = true) {
            throw IllegalStateException("Provider crashed")
        }
        assertFalse(fromError.available)
        assertTrue(fromError.isFriday)
        assertTrue(fromError.gentleRemembranceEnabled)
    }

    @Test
    fun parseRow_parsesUnionColumnsAndDefaultsMissingEnabledToTrue() {
        val fullOn = SahlPrayerStateClient.parseRow(1, 1, 1, fallbackIsFriday = false)
        assertTrue(fullOn.available)
        assertTrue(fullOn.inPrayerWindow)
        assertTrue(fullOn.isFriday)
        assertTrue(fullOn.gentleRemembranceEnabled)

        val remoteOff = SahlPrayerStateClient.parseRow(0, 0, 0, fallbackIsFriday = true)
        assertTrue(remoteOff.available)
        assertFalse(remoteOff.inPrayerWindow)
        assertFalse(remoteOff.isFriday)
        assertFalse(remoteOff.gentleRemembranceEnabled)

        val partial = SahlPrayerStateClient.parseRow(1, null, null, fallbackIsFriday = true)
        assertTrue(partial.available)
        assertTrue(partial.inPrayerWindow)
        assertTrue(partial.isFriday)
        assertTrue(partial.gentleRemembranceEnabled)
    }

    @Test
    fun isFridayToday_detectsFridayAccurately() {
        assertTrue(SahlPrayerStateClient.isFridayToday(LocalDate.of(2026, 12, 25)))
        assertFalse(SahlPrayerStateClient.isFridayToday(LocalDate.of(2026, 12, 26)))
    }

    @Test
    fun chips_preserveExactArabicAndEnglishSets() {
        assertEquals(7, KindQuickReplies.ARABIC_CHIPS.size)
        assertEquals(6, KindQuickReplies.ENGLISH_CHIPS.size)

        val neutral = SahlPrayerState(inPrayerWindow = false, isFriday = false, gentleRemembranceEnabled = true)
        assertEquals(KindQuickReplies.ARABIC_CHIPS, KindQuickReplies.chipsFor(isArabic = true, state = neutral))
        assertEquals(KindQuickReplies.ENGLISH_CHIPS, KindQuickReplies.chipsFor(isArabic = false, state = neutral))
    }

    @Test
    fun chips_floatInPrayerChipFirstWhenInPrayerWindow() {
        val state = SahlPrayerState(inPrayerWindow = true, isFriday = false, gentleRemembranceEnabled = true, available = true)
        val ar = KindQuickReplies.chipsFor(isArabic = true, state = state)
        assertEquals(KindQuickReplies.AR_IN_PRAYER, ar.first())
        assertEquals(7, ar.size)
        assertEquals(ar.size, ar.toSet().size)
        assertTrue(KindQuickReplies.isContextHighlighted(KindQuickReplies.AR_IN_PRAYER, true, state))
        assertFalse(KindQuickReplies.isContextHighlighted(KindQuickReplies.AR_FRIDAY, true, state))

        val en = KindQuickReplies.chipsFor(isArabic = false, state = state)
        assertEquals(KindQuickReplies.EN_IN_PRAYER, en.first())
        assertEquals(6, en.size)
        assertEquals(en.size, en.toSet().size)
    }

    @Test
    fun chips_floatFridayChipFirstWhenFriday() {
        val state = SahlPrayerState(inPrayerWindow = false, isFriday = true, gentleRemembranceEnabled = true, available = true)
        val ar = KindQuickReplies.chipsFor(isArabic = true, state = state)
        assertEquals(KindQuickReplies.AR_FRIDAY, ar.first())
        assertEquals(7, ar.size)
        assertTrue(KindQuickReplies.isContextHighlighted(KindQuickReplies.AR_FRIDAY, true, state))

        val en = KindQuickReplies.chipsFor(isArabic = false, state = state)
        assertEquals(KindQuickReplies.EN_FRIDAY, en.first())
        assertEquals(6, en.size)
        assertTrue(KindQuickReplies.isContextHighlighted(KindQuickReplies.EN_FRIDAY, false, state))
    }

    @Test
    fun chips_whenBothInPrayerAndFriday_prayerFirstThenFriday() {
        val state = SahlPrayerState(inPrayerWindow = true, isFriday = true, gentleRemembranceEnabled = true, available = true)
        val ar = KindQuickReplies.chipsFor(isArabic = true, state = state)
        assertEquals(KindQuickReplies.AR_IN_PRAYER, ar[0])
        assertEquals(KindQuickReplies.AR_FRIDAY, ar[1])

        val en = KindQuickReplies.chipsFor(isArabic = false, state = state)
        assertEquals(KindQuickReplies.EN_IN_PRAYER, en[0])
        assertEquals(KindQuickReplies.EN_FRIDAY, en[1])
    }

    @Test
    fun settingsToggleGating_requiresBothLocalAndRemoteEnabled() {
        val remoteOn = SahlPrayerState(gentleRemembranceEnabled = true, available = true)
        val remoteOff = SahlPrayerState(gentleRemembranceEnabled = false, available = true)
        val standalone = SahlPrayerStateClient.fallbackState(isFriday = false)

        assertTrue(SahlPrayerStateClient.shouldShowQuickReplies(localEnabled = true, state = remoteOn))
        assertTrue(SahlPrayerStateClient.shouldShowQuickReplies(localEnabled = true, state = standalone))
        assertFalse(SahlPrayerStateClient.shouldShowQuickReplies(localEnabled = false, state = remoteOn))
        assertFalse(SahlPrayerStateClient.shouldShowQuickReplies(localEnabled = false, state = standalone))
        assertFalse(SahlPrayerStateClient.shouldShowQuickReplies(localEnabled = true, state = remoteOff))
        assertFalse(SahlPrayerStateClient.shouldShowQuickReplies(localEnabled = false, state = remoteOff))
    }
}
