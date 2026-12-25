package com.sahl.messages

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Snapshot returned from `content://com.sahl.adhan.union/prayer_state`.
 * When SahlAdhan is absent or unreachable, [available] is false and safe standalone defaults apply.
 */
data class SahlPrayerState(
    val inPrayerWindow: Boolean = false,
    val isFriday: Boolean = false,
    val gentleRemembranceEnabled: Boolean = true,
    val available: Boolean = false
)

/**
 * Reads gentle-remembrance and prayer-window context from SahlAdhan via Sahl Union.
 * Falls back gracefully so SahlMessages works cleanly standalone.
 */
object SahlPrayerStateClient {
    const val UNION_AUTHORITY = "com.sahl.adhan.union"
    const val PRAYER_STATE_URI = "content://com.sahl.adhan.union/prayer_state"
    const val COL_IN_PRAYER_WINDOW = "in_prayer_window"
    const val COL_IS_FRIDAY = "is_friday"
    const val COL_GENTLE_REMEMBRANCE_ENABLED = "gentle_remembrance_enabled"
    const val PREF_GENTLE_REMEMBRANCE = "gentle_remembrance"

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun isLocalEnabled(context: Context): Boolean =
        Sahl.prefs(context).getBoolean(PREF_GENTLE_REMEMBRANCE, true)

    fun shouldShowQuickReplies(localEnabled: Boolean, state: SahlPrayerState): Boolean =
        localEnabled && state.gentleRemembranceEnabled

    fun isFridayToday(date: LocalDate = LocalDate.now()): Boolean =
        date.dayOfWeek == DayOfWeek.FRIDAY

    fun fallbackState(isFriday: Boolean = false): SahlPrayerState =
        SahlPrayerState(
            inPrayerWindow = false,
            isFriday = isFriday,
            gentleRemembranceEnabled = true,
            available = false
        )

    fun parseRow(
        inPrayerWindow: Int?,
        isFriday: Int?,
        gentleRemembranceEnabled: Int?,
        fallbackIsFriday: Boolean = false
    ): SahlPrayerState = SahlPrayerState(
        inPrayerWindow = inPrayerWindow == 1,
        isFriday = if (isFriday != null) isFriday == 1 else fallbackIsFriday,
        // Missing/null column defaults to enabled; only explicit 0 disables it.
        gentleRemembranceEnabled = gentleRemembranceEnabled != 0,
        available = true
    )

    internal fun queryWithFallback(
        fallbackIsFriday: Boolean = false,
        fetcher: () -> SahlPrayerState?
    ): SahlPrayerState = try {
        fetcher() ?: fallbackState(fallbackIsFriday)
    } catch (_: SecurityException) {
        fallbackState(fallbackIsFriday)
    } catch (_: Exception) {
        fallbackState(fallbackIsFriday)
    }

    fun query(context: Context, fallbackIsFriday: Boolean = isFridayToday()): SahlPrayerState =
        queryWithFallback(fallbackIsFriday) {
            val uri = Uri.parse(PRAYER_STATE_URI)
            context.contentResolver.query(
                uri,
                arrayOf(COL_IN_PRAYER_WINDOW, COL_IS_FRIDAY, COL_GENTLE_REMEMBRANCE_ENABLED),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                fun readIntOrNull(column: String): Int? {
                    val idx = cursor.getColumnIndex(column)
                    if (idx < 0 || cursor.isNull(idx)) return null
                    return cursor.getInt(idx)
                }
                parseRow(
                    inPrayerWindow = readIntOrNull(COL_IN_PRAYER_WINDOW),
                    isFriday = readIntOrNull(COL_IS_FRIDAY),
                    gentleRemembranceEnabled = readIntOrNull(COL_GENTLE_REMEMBRANCE_ENABLED),
                    fallbackIsFriday = fallbackIsFriday
                )
            }
        }

    fun queryAsync(context: Context, onResult: (SahlPrayerState) -> Unit) {
        val appContext = context.applicationContext
        Sahl.io.execute {
            val state = query(appContext)
            mainHandler.post { onResult(state) }
        }
    }
}

/**
 * Pure Kotlin registry and context-aware ordering for 1-tap kind quick-reply chips.
 * Chips only populate the composer input so users review and tap Send themselves.
 */
object KindQuickReplies {
    const val AR_IN_PRAYER = "في الصلاة الآن، سأرد عليك قريباً"
    const val AR_FRIDAY = "جمعة مباركة، اللهم صلِّ وسلّم على نبينا محمد"
    const val EN_IN_PRAYER = "In prayer now, I'll reply shortly."
    const val EN_FRIDAY = "Jumu'ah Mubarak"

    val ARABIC_CHIPS: List<String> = listOf(
        "السلام عليكم ورحمة الله وبركاته",
        "جزاك الله خيراً",
        "تقبل الله طاعتكم",
        "شفاك الله وعافاك",
        "بارك الله فيك",
        AR_IN_PRAYER,
        AR_FRIDAY
    )

    val ENGLISH_CHIPS: List<String> = listOf(
        "Assalamu Alaikum",
        "JazakAllah Khair",
        "May Allah bless you",
        "Wishing you a speedy recovery",
        EN_IN_PRAYER,
        EN_FRIDAY
    )

    fun chipsFor(isArabic: Boolean, state: SahlPrayerState): List<String> {
        val base = if (isArabic) ARABIC_CHIPS else ENGLISH_CHIPS
        val prayerChip = if (isArabic) AR_IN_PRAYER else EN_IN_PRAYER
        val fridayChip = if (isArabic) AR_FRIDAY else EN_FRIDAY

        val ordered = base.toMutableList()
        if (state.isFriday) {
            ordered.remove(fridayChip)
            ordered.add(0, fridayChip)
        }
        if (state.inPrayerWindow) {
            ordered.remove(prayerChip)
            ordered.add(0, prayerChip)
        }
        return ordered
    }

    fun isContextHighlighted(chip: String, isArabic: Boolean, state: SahlPrayerState): Boolean {
        val prayerChip = if (isArabic) AR_IN_PRAYER else EN_IN_PRAYER
        val fridayChip = if (isArabic) AR_FRIDAY else EN_FRIDAY
        return (state.inPrayerWindow && chip == prayerChip) || (state.isFriday && chip == fridayChip)
    }
}
