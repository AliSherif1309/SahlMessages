package com.sahl.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditUpgradeTest {

    // ---------- 1. Sms.otp ----------
    @Test
    fun otp_extractsEnglishAndArabicTriggers() {
        assertEquals("482913", Sms.otp("Your verification code is 482913"))
        assertEquals("9041", Sms.otp("Use passcode 9041 to sign in"))
        assertEquals("731902", Sms.otp("Your 2FA one-time code: 731902"))
        assertEquals("558214", Sms.otp("رمز التحقق الخاص بك هو 558214"))
        assertEquals("661209", Sms.otp("كود التفعيل: 661209"))
    }

    @Test
    fun otp_prefersCodeClosestToTriggerAndSkipsCardLast4AndYear() {
        assertEquals("839201", Sms.otp("Card ending 4321 purchase in 2026. Your OTP is 839201"))
        assertEquals("492011", Sms.otp("Your login code for 2026 is 492011. Do not share."))
        assertEquals("7153", Sms.otp("بطاقتك تنتهي 9911، رمز التحقق: 7153"))
        assertNull(Sms.otp("Your card ending 1234 was charged QAR 50 on 2026"))
        assertNull(Sms.otp("Your OTP expired in 2026. Please request a new one."))
    }

    @Test
    fun otp_returnsNullWithoutTrigger() {
        assertNull(Sms.otp("Meet me at 1234 West Bay"))
        assertNull(Sms.otp("Invoice total is 4500"))
    }

    // ---------- 2. Category normalized Arabic matching ----------
    @Test
    fun category_matchesNormalizedArabicBankAndPromoWords() {
        assertEquals(Category.BANKS, Category.of("QNB", "تم خصم 100 ريال من بطاقة مدى", inContacts = false))
        assertEquals(Category.BANKS, Category.of("CBQ", "تم إيداع راتبك الشهري في الحساب", inContacts = false))
        assertEquals(Category.OFFERS, Category.of("Ooredoo", "اشترك في باقة البيانات الجديدة واحصل على هدية", inContacts = false))
    }

    // ---------- 3. BankSummary normalized Arabic matching ----------
    @Test
    fun bankSummary_matchesNormalizedArabicDebitAndCredit() {
        assertTrue(BankSummary.matchesDebit(Norm.text("تم تحويل إلى حساب آخر مبلغ 250 ريال")))
        assertTrue(BankSummary.matchesCredit(Norm.text("تم إضافة مبلغ 500 ريال إلى حسابك")))
        assertTrue(BankSummary.matchesCredit(Norm.text("إيداع نقدي بمبلغ 1000 ريال")))
    }

    // ---------- 4. Norm.findNormalizedRanges ----------
    @Test
    fun norm_findNormalizedRanges_matchesArabicVariantsAndDiacritics() {
        val original = "تَحويل إلى البطاقة المميزة"
        val ranges = Norm.findNormalizedRanges(original, "الي")
        assertEquals(1, ranges.size)
        assertEquals("إلى", original.substring(ranges[0]))

        val ranges2 = Norm.findNormalizedRanges(original, "البطاقه")
        assertEquals(1, ranges2.size)
        assertEquals("البطاقة", original.substring(ranges2[0]))
    }

    // ---------- 5. Pdu.Reader bounds safety ----------
    @Test
    fun pduReader_handlesTruncatedBuffersSafely() {
        val empty = Pdu.Reader(ByteArray(0))
        assertEquals(0, empty.u8())
        assertEquals(0, empty.uintvar())
        assertEquals("", empty.cstr())
        assertEquals(0, empty.value().size)

        // Length prefix says 20 bytes, only 2 bytes remain
        val shortLen = Pdu.Reader(byteArrayOf(20, 0x41, 0x42))
        val v = shortLen.value()
        assertEquals(2, v.size)
        assertEquals("AB", String(v, Charsets.US_ASCII))

        // uintvar continuation bit never terminates
        val endless = Pdu.Reader(byteArrayOf(0x81.toByte(), 0x81.toByte(), 0x81.toByte()))
        endless.uintvar() // must not throw

        // parts() with truncated header/data length
        assertTrue(Pdu.parts(byteArrayOf(0x05, 0x10, 0x20), 0).isEmpty())
        assertTrue(Pdu.parts(byteArrayOf(0x01, 0x05), -1).isEmpty())
        assertTrue(Pdu.parts(byteArrayOf(0x01, 0x05), 99).isEmpty())
    }
}
