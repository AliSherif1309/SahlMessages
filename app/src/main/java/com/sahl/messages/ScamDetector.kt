package com.sahl.messages

import android.content.Context
import android.net.Uri
import java.util.Locale

/**
 * Self-contained Arabic + English phishing/scam heuristic scorer and URL extractor for SahlMessages.
 * Mirrors SahlTools's MessageScamScorer so SahlMessages stays protected even if SahlTools isn't installed.
 */
object ScamDetector {
    private val diacritics = Regex("[\u064B-\u065F\u0670\u0640]")
    private val maskedTrackingRegex = Regex("""[a-z]{2}\d{2,6}\*{3,}\d{1,4}|\*{4,}""", RegexOption.IGNORE_CASE)
    private val urgencyRegex = Regex(
        """(خلال\s*(مده\s*اقصاها\s*)?(24|48|72)\s*ساعه|خلال\s*ساعات|فورا|سيتم\s*(ايقاف|حجز|الغاء|ارجاع)|within\s*(24|48)\s*hours|urgent\s*action|account\s*suspended)"""
    )
    private val lureActionRegex = Regex(
        """(تحديث\s*البيانات|تاكيد\s*البيانات|تتبع\s*وتحديث|دفع\s*رسوم|رسوم\s*جمركيه|تحرير\s*الشحنه|استئناف\s*عمليه\s*الشحن|عبر\s*الرابط|update\s*your\s*(details|address)|customs\s*fee|pay\s*fee)"""
    )
    private val phonePrefixRegex = Regex("""^\+(\d{1,3})""")
    private val urlRegex = Regex("""https?://[^\s<>"')]+|www\.[^\s<>"')]+""", RegexOption.IGNORE_CASE)

    private data class Entity(val name: String, val keywords: List<String>, val expectedCc: String?)

    private val entities = listOf(
        Entity("Qatar Post", listOf("qatarpost", "qpost", "قطر بوست", "بريد قطر"), "+974"),
        Entity("Qatar Customs", listOf("customs", "الجمارك", "الهيئة العامة للجمارك", "الحجز الجمركي"), "+974"),
        Entity("MOI / Metrash", listOf("metrash", "مطراش", "وزارة الداخلية", "moi-qa"), "+974"),
        Entity("Qatar Bank", listOf("qnb", "cbq", "qib", "dukhanbank", "masraf", "بنك قطر", "التجاري", "المصرف"), "+974"),
        Entity("Ooredoo / Vodafone QA", listOf("ooredoo", "vodafone", "أوريدو", "فودافون"), "+974"),
        Entity("Courier / Delivery", listOf("aramex", "dhl", "fedex", "ups", "أرامكس"), null)
    )

    data class Result(val score: Int, val highRisk: Boolean, val reasons: List<String>)

    fun normalizeArabic(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input.replace(diacritics, "").lowercase(Locale.US)) {
            sb.append(
                when (ch) {
                    'أ', 'إ', 'آ' -> 'ا'
                    'ة' -> 'ه'
                    'ى' -> 'ي'
                    '٠' -> '0'; '١' -> '1'; '٢' -> '2'; '٣' -> '3'; '٤' -> '4'
                    '٥' -> '5'; '٦' -> '6'; '٧' -> '7'; '٨' -> '8'; '٩' -> '9'
                    else -> ch
                }
            )
        }
        return sb.toString()
    }

    fun evaluate(c: Context, sender: String, body: String, knownContact: Boolean): Result {
        if (knownContact || body.isBlank()) return Result(0, false, emptyList())
        val isAr = c.resources.configuration.locales[0].language == "ar"
        val normBody = normalizeArabic(body)
        val normSender = normalizeArabic(sender)
        var score = 0
        val reasons = ArrayList<String>()

        val claimed = entities.firstOrNull { e ->
            e.keywords.any { normBody.contains(normalizeArabic(it)) }
        }
        if (claimed != null) {
            val senderOk = claimed.keywords.any { normSender.contains(normalizeArabic(it)) } ||
                normSender.contains(claimed.name.lowercase(Locale.US))
            if (!senderOk) {
                score += 45
                reasons += if (isAr) "يدّعي أنه ${claimed.name} من مرسل غير مرتبط"
                else "Claims to be ${claimed.name} from unrelated sender"
            }
            val ccMatch = phonePrefixRegex.find(sender.replace(" ", ""))
            if (claimed.expectedCc != null && ccMatch != null && "+${ccMatch.groupValues[1]}" != claimed.expectedCc) {
                score += 40
                reasons += if (isAr) "رقم دولي ينتحل جهة محلية" else "Foreign number impersonating local entity"
            }
        }
        if (maskedTrackingRegex.containsMatchIn(body)) {
            score += 25
            reasons += if (isAr) "رقم تتبع مخفي جزئيًا" else "Masked tracking number"
        }
        if (urgencyRegex.containsMatchIn(normBody)) {
            score += 20
            reasons += if (isAr) "ضغط وقت أو تهديد" else "Artificial urgency"
        }
        if (lureActionRegex.containsMatchIn(normBody)) {
            score += 25
            reasons += if (isAr) "يطلب تحديث بيانات أو رسوم عبر رابط" else "Requests data update or fee via link"
        }
        val capped = score.coerceAtMost(100)
        return Result(capped, capped >= 65, reasons)
    }

    fun extractUrls(body: String): List<String> =
        urlRegex.findAll(body)
            .map { m ->
                val raw = m.value.trimEnd('.', ',', ')', ']', '!', '?', '،', '؟')
                if (raw.startsWith("http", ignoreCase = true)) raw else "https://$raw"
            }
            .distinct()
            .toList()

    fun extractDomain(url: String): String =
        runCatching { Uri.parse(url).host?.lowercase(Locale.US)?.removePrefix("www.") }.getOrNull() ?: url
}
