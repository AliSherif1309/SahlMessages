package com.sahl.messages

import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class ArabicStringsQualityTest {
    private fun strings(locale: String): Map<String, String> {
        val relative = "src/main/res/$locale/strings.xml"
        val file = listOf(File(relative), File("app", relative)).first { it.isFile }
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val nodes = factory.newDocumentBuilder().parse(file).getElementsByTagName("string")
        val result = linkedMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val key = node.attributes.getNamedItem("name").nodeValue
            assertTrue("Duplicate key: $key", !result.containsKey(key))
            result[key] = node.textContent
        }
        return result
    }

    @Test fun parityAndFormatting() {
        val en = strings("values")
        val ar = strings("values-ar")
        assertEquals(en.keys, ar.keys)
        val format = Regex("%(?:\\d+\\$)?[sdif]|%%")
        val newline = Regex("\\\\n")
        for ((key, value) in ar) {
            assertTrue("Empty translation: $key", value.isNotBlank())
            assertEquals("Format placeholders: $key",
                format.findAll(en.getValue(key)).map { it.value }.sorted().toList(),
                format.findAll(value).map { it.value }.sorted().toList())
            assertEquals("Newline escapes: $key", newline.findAll(en.getValue(key)).count(),
                newline.findAll(value).count())
        }
    }

    @Test fun orthographyAndPunctuation() {
        val forbidden = listOf("اعدادات", "اشعارات", "اضافة", "الغاء", "اغلاق",
            "انشاء", "ايقاف", "اظهار", "اخفاء", "اعادة", "ارسال", "اذن",
            "امس", "او", "اكثر", "اقل", "افضل", "اسبوع", "اخرى",
            "علي", "الي", "حتي", "متي", "قائمه", "نسخه", "مهمه", "عاده",
            "الاعدادات", "الاشعارات", "الارسال", "الاذن", "الاضافة",
            "الاغلاق", "الانشاء", "الايقاف", "الاظهار", "الاخفاء", "الاعادة")
        val wrong = Regex("(?<![\\p{L}\\p{M}])(?:و|ف|ب|ل)?(?:" + forbidden.joinToString("|") + ")(?![\\p{L}\\p{M}])")
        for ((key, value) in strings("values-ar")) {
            assertTrue("Arabic spelling: $key", !wrong.containsMatchIn(value))
            assertTrue("Use Arabic punctuation: $key", !Regex("[,?;]").containsMatchIn(value))
        }
    }

    @Test fun standardSahlLabels() {
        val ar = strings("values-ar")
        val labels = mapOf("settings" to "الإعدادات", "theme" to "المظهر",
            "system" to "افتراضي النظام", "light" to "فاتح", "dark" to "داكن",
            "check_updates" to "التحقق من التحديثات", "save" to "حفظ",
            "cancel" to "إلغاء", "delete" to "حذف", "edit" to "تعديل",
            "add" to "إضافة", "union" to "اتحاد سهل")
        for ((key, expected) in labels) assertEquals(key, expected, ar[key])
    }
}
