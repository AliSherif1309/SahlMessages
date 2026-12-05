package com.sahl.messages

import android.content.SharedPreferences
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesToolsHubTest {

    /** Pure-JVM in-memory SharedPreferences implementation for unit testing without Android stubs. */
    private class InMemorySharedPreferences(initial: Map<String, Any> = emptyMap()) : SharedPreferences {
        private val data = LinkedHashMap<String, Any>()

        init {
            for ((k, v) in initial) {
                data[k] = if (v is Set<*>) LinkedHashSet(v.filterIsInstance<String>()) else v
            }
        }

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (data[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (data[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (data[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl()

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private inner class EditorImpl : SharedPreferences.Editor {
            private var clearAll = false
            private val removals = LinkedHashSet<String>()
            private val updates = LinkedHashMap<String, Any>()

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
                if (value == null) remove(key) else { removals.remove(key); updates[key] = value }
            }

            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (values == null) remove(key) else { removals.remove(key); updates[key] = LinkedHashSet(values) }
            }

            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
                removals.remove(key); updates[key] = value
            }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
                removals.remove(key); updates[key] = value
            }

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
                removals.remove(key); updates[key] = value
            }

            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
                removals.remove(key); updates[key] = value
            }

            override fun remove(key: String): SharedPreferences.Editor = apply {
                updates.remove(key); removals.add(key)
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true; updates.clear(); removals.clear()
            }

            override fun commit(): Boolean {
                if (clearAll) data.clear()
                for (k in removals) data.remove(k)
                for ((k, v) in updates) data[k] = v
                return true
            }

            override fun apply() {
                commit()
            }
        }
    }

    @Test
    fun roundTripPreservesAllPreferenceTypesAndMessagesKeys() {
        val source = InMemorySharedPreferences(
            mapOf(
                // App settings & own numbers
                "lang" to "ar",
                "theme" to "dark",
                "my_numbers" to "55551234, 33339876",
                "hide_previews" to true,
                "undo_send" to false,
                "delivery" to true,
                "align_contacts_vault" to true,
                "prayer_silence" to true,
                "clean_codes" to true,
                "otp_clean_hours" to 24,
                // Thread & spam sets (StringSet)
                "pinned" to setOf("10", "20"),
                "muted" to setOf("30"),
                "hidden_chats" to setOf("40"),
                "archived_threads" to setOf("50", "51"),
                "locked_threads" to setOf("60"),
                "spam_threads" to setOf("70"),
                "blocked_senders" to setOf("55001122", "promo_co"),
                // JSON strings for rules, snippets, stars
                "spam_rules" to """["casino","free prize"]""",
                "snippets" to """[{"id":1,"t":"IBAN","b":"QA00XXXX"}]""",
                "stars" to """[{"k":"sms:1","t":10,"a":"55551234","b":"Hello"}]""",
                // Explicit Long & Float coverage
                "sample_long" to 9_876_543_210_123L,
                "sample_float" to 1.75f
            )
        )

        val json = MessagesBackup.exportPrefs(source, exportedAt = 1700000000000L)
        val root = JSONObject(json)
        assertEquals(MessagesBackup.APP_ID, root.getString("appId"))
        assertEquals(MessagesBackup.SCHEMA_VERSION, root.getInt("schemaVersion"))
        assertEquals(1700000000000L, root.getLong("exportedAt"))

        val target = InMemorySharedPreferences(mapOf("stale_key" to "should_be_removed"))
        val result = MessagesBackup.importIntoPrefs(target, json)
        assertTrue("Expected import success, got: $result", result.isSuccess)
        assertEquals(22, result.getOrThrow())

        // Verify exact values and runtime types
        assertEquals("ar", target.all["lang"])
        assertEquals("dark", target.all["theme"])
        assertEquals("55551234, 33339876", target.all["my_numbers"])
        assertEquals(true, target.all["hide_previews"])
        assertEquals(false, target.all["undo_send"])
        assertEquals(24, target.all["otp_clean_hours"])
        assertTrue(target.all["otp_clean_hours"] is Int)
        assertEquals(9_876_543_210_123L, target.all["sample_long"])
        assertTrue(target.all["sample_long"] is Long)
        assertEquals(1.75f, target.all["sample_float"] as Float, 0.0001f)
        assertTrue(target.all["sample_float"] is Float)
        assertEquals(setOf("10", "20"), target.getStringSet("pinned", null))
        assertEquals(setOf("50", "51"), target.getStringSet("archived_threads", null))
        assertEquals(setOf("60"), target.getStringSet("locked_threads", null))
        assertEquals(setOf("55001122", "promo_co"), target.getStringSet("blocked_senders", null))
        assertEquals("""["casino","free prize"]""", target.getString("spam_rules", null))
        assertEquals("""[{"id":1,"t":"IBAN","b":"QA00XXXX"}]""", target.getString("snippets", null))
        assertEquals("""[{"k":"sms:1","t":10,"a":"55551234","b":"Hello"}]""", target.getString("stars", null))
        assertFalse("Stale non-transient key should be cleared on restore", target.contains("stale_key"))
    }

    @Test
    fun transientCacheDraftsUpdateAndNotificationKeysAreExcluded() {
        val source = InMemorySharedPreferences(
            mapOf(
                "my_numbers" to "55551234",
                "hide_previews" to true,
                // Transient keys that must never be exported
                "list_cache" to """[{"id":1,"s":"cached"}]""",
                "drafts" to """{"t:1":"unsent text"}""",
                "lastUpdateCheck" to 1700000123456L,
                "last_clean" to 1700000123999L,
                "crash" to "NullPointerException...",
                "n_42" to "line1\u0001line2",
                "na_42" to "55551234",
                "ng_42" to "Family",
                "ns_42" to 2
            )
        )

        val json = MessagesBackup.exportPrefs(source)
        val prefsObj = JSONObject(json).getJSONObject("prefs")

        assertTrue(prefsObj.has("my_numbers"))
        assertTrue(prefsObj.has("hide_previews"))
        assertFalse(prefsObj.has("list_cache"))
        assertFalse(prefsObj.has("drafts"))
        assertFalse(prefsObj.has("lastUpdateCheck"))
        assertFalse(prefsObj.has("last_clean"))
        assertFalse(prefsObj.has("crash"))
        assertFalse(prefsObj.has("n_42"))
        assertFalse(prefsObj.has("na_42"))
        assertFalse(prefsObj.has("ng_42"))
        assertFalse(prefsObj.has("ns_42"))

        // Even if a backup file was hand-edited to include transient keys, import ignores them
        // and leaves existing device-local transient keys untouched.
        prefsObj.put("list_cache", JSONObject().put("type", "string").put("value", "injected"))
        prefsObj.put("lastUpdateCheck", JSONObject().put("type", "long").put("value", 999L))
        val modifiedJson = JSONObject(json).put("prefs", prefsObj).toString()

        val target = InMemorySharedPreferences(
            mapOf(
                "list_cache" to "device_local_cache",
                "lastUpdateCheck" to 12345L
            )
        )
        val result = MessagesBackup.importIntoPrefs(target, modifiedJson)
        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrThrow())
        assertEquals("55551234", target.getString("my_numbers", null))
        assertEquals("device_local_cache", target.getString("list_cache", null))
        assertEquals(12345L, target.getLong("lastUpdateCheck", -1L))
    }

    @Test
    fun rejectsCorruptedWrongAppIdUnsupportedSchemaAndEmptyWithoutMutatingPrefs() {
        val original = mapOf<String, Any>(
            "my_numbers" to "55551234",
            "hide_previews" to true,
            "otp_clean_hours" to 1,
            "pinned" to setOf("7")
        )
        val target = InMemorySharedPreferences(original)

        val invalidPayloads = listOf(
            "",
            "   \n\t  ",
            "{not valid json",
            "[]",
            // Wrong appId
            """{"appId":"com.sahl.phone","schemaVersion":1,"prefs":{}}""",
            // Missing appId
            """{"schemaVersion":1,"prefs":{}}""",
            // Unsupported schemaVersion
            """{"appId":"com.sahl.messages","schemaVersion":2,"prefs":{}}""",
            """{"appId":"com.sahl.messages","schemaVersion":0,"prefs":{}}""",
            """{"appId":"com.sahl.messages","schemaVersion":"1","prefs":{}}""",
            """{"appId":"com.sahl.messages","schemaVersion":1.5,"prefs":{}}""",
            // Missing prefs
            """{"appId":"com.sahl.messages","schemaVersion":1}""",
            // Mismatched entry type
            """{"appId":"com.sahl.messages","schemaVersion":1,"prefs":{"otp_clean_hours":{"type":"int","value":"24"}}}""",
            // Unknown entry type
            """{"appId":"com.sahl.messages","schemaVersion":1,"prefs":{"x":{"type":"double","value":1.2}}}""",
            // Non-string in string_set
            """{"appId":"com.sahl.messages","schemaVersion":1,"prefs":{"pinned":{"type":"string_set","value":["1",2]}}}"""
        )

        for (payload in invalidPayloads) {
            val res = MessagesBackup.importIntoPrefs(target, payload)
            assertTrue("Expected failure for payload: $payload", res.isFailure)
            assertNotNull(res.exceptionOrNull())
            // Assert existing preferences were NOT mutated or cleared
            assertEquals("55551234", target.getString("my_numbers", null))
            assertEquals(true, target.getBoolean("hide_previews", false))
            assertEquals(1, target.getInt("otp_clean_hours", -1))
            assertEquals(setOf("7"), target.getStringSet("pinned", null))
            assertEquals(4, target.all.size)
        }
    }
}
