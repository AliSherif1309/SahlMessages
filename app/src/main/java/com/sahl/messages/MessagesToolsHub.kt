package com.sahl.messages

import android.Manifest
import android.app.AlarmManager
import android.app.Dialog
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.provider.Telephony
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON backup/restore for Sahl Messages SharedPreferences ("sahl").
 * Preserves exact preference types while excluding purely transient caches and timestamps.
 */
object MessagesBackup {
    const val SCHEMA_VERSION = 1
    const val APP_ID = "com.sahl.messages"
    const val DEFAULT_FILE_NAME = "sahl-messages-settings.json"

    private val TRANSIENT_EXACT_KEYS = setOf(
        "list_cache",       // 60-thread inbox cache (Sms.kt)
        "drafts",           // volatile unsent drafts (Features.kt)
        "lastUpdateCheck",  // daily GitHub release check timestamp (Updater.kt)
        "last_clean",       // OTP auto-cleanup timestamp (Smart.kt)
        "crash"             // last crash report log (Sahl.kt)
    )

    // Active per-thread notification buffer keys (Sms.kt Notify)
    private val TRANSIENT_PREFIXES = listOf("n_", "na_", "ng_", "ns_")

    fun isTransientKey(key: String): Boolean =
        key in TRANSIENT_EXACT_KEYS || TRANSIENT_PREFIXES.any { key.startsWith(it) }

    fun exportPrefs(prefs: SharedPreferences, exportedAt: Long = System.currentTimeMillis()): String =
        exportMap(prefs.all, exportedAt)

    fun exportMap(entries: Map<String, *>, exportedAt: Long = System.currentTimeMillis()): String {
        val prefsObj = JSONObject()
        for (key in entries.keys.sorted()) {
            if (isTransientKey(key)) continue
            val value = entries[key] ?: continue
            val item = encodeValue(value) ?: continue
            prefsObj.put(key, item)
        }
        return JSONObject()
            .put("appId", APP_ID)
            .put("schemaVersion", SCHEMA_VERSION)
            .put("exportedAt", exportedAt)
            .put("prefs", prefsObj)
            .toString(2)
    }

    private fun encodeValue(value: Any): JSONObject? = when (value) {
        is Boolean -> JSONObject().put("type", "boolean").put("value", value)
        is Int -> JSONObject().put("type", "int").put("value", value)
        is Long -> JSONObject().put("type", "long").put("value", value)
        is Float -> if (value.isFinite()) JSONObject().put("type", "float").put("value", value.toDouble()) else null
        is String -> JSONObject().put("type", "string").put("value", value)
        is Set<*> -> {
            val arr = JSONArray()
            value.filterIsInstance<String>().sorted().forEach { arr.put(it) }
            JSONObject().put("type", "string_set").put("value", arr)
        }
        else -> null
    }

    /**
     * Strictly parses and validates a JSON backup payload without mutating any preferences.
     * Throws [IllegalArgumentException] or [org.json.JSONException] on any invalid input.
     */
    fun parse(json: String): Map<String, Any> {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("Empty backup payload")
        val root = JSONObject(trimmed)

        val appId = root.opt("appId")
        if (appId !is String || appId != APP_ID) {
            throw IllegalArgumentException("Invalid appId: $appId")
        }

        val rawVersion = root.opt("schemaVersion")
        if (rawVersion !is Number || rawVersion.toInt() != SCHEMA_VERSION || rawVersion.toDouble() != SCHEMA_VERSION.toDouble()) {
            throw IllegalArgumentException("Unsupported schemaVersion: $rawVersion")
        }

        val prefsObj = root.optJSONObject("prefs")
            ?: throw IllegalArgumentException("Missing prefs object")

        val out = LinkedHashMap<String, Any>()
        val keys = prefsObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (isTransientKey(key)) continue
            val entry = prefsObj.optJSONObject(key)
                ?: throw IllegalArgumentException("Malformed entry for key: $key")
            val type = entry.opt("type") as? String
                ?: throw IllegalArgumentException("Missing type for key: $key")
            if (!entry.has("value") || entry.isNull("value")) {
                throw IllegalArgumentException("Missing value for key: $key")
            }
            val rawVal = entry.get("value")
            out[key] = decodeValue(key, type, rawVal)
        }
        return out
    }

    private fun decodeValue(key: String, type: String, rawVal: Any): Any = when (type) {
        "boolean" -> rawVal as? Boolean
            ?: throw IllegalArgumentException("Expected boolean for key: $key")
        "int" -> {
            if (rawVal !is Number) throw IllegalArgumentException("Expected int for key: $key")
            when (rawVal) {
                is Int, is Short, is Byte -> rawVal.toInt()
                is Long -> {
                    if (rawVal < Int.MIN_VALUE || rawVal > Int.MAX_VALUE) {
                        throw IllegalArgumentException("Out-of-range int for key: $key")
                    }
                    rawVal.toInt()
                }
                is java.math.BigDecimal -> try {
                    rawVal.intValueExact()
                } catch (_: ArithmeticException) {
                    throw IllegalArgumentException("Non-integer or out-of-range int for key: $key")
                }
                else -> {
                    val d = rawVal.toDouble()
                    val l = rawVal.toLong()
                    if (d != l.toDouble() || l < Int.MIN_VALUE || l > Int.MAX_VALUE) {
                        throw IllegalArgumentException("Out-of-range int for key: $key")
                    }
                    l.toInt()
                }
            }
        }
        "long" -> {
            if (rawVal !is Number) throw IllegalArgumentException("Expected long for key: $key")
            when (rawVal) {
                is Int, is Long, is Short, is Byte -> rawVal.toLong()
                is java.math.BigDecimal -> try {
                    rawVal.longValueExact()
                } catch (_: ArithmeticException) {
                    throw IllegalArgumentException("Non-integer or out-of-range long for key: $key")
                }
                else -> {
                    val d = rawVal.toDouble()
                    val l = rawVal.toLong()
                    if (d != l.toDouble()) throw IllegalArgumentException("Non-integer long for key: $key")
                    l
                }
            }
        }
        "float" -> {
            if (rawVal !is Number) throw IllegalArgumentException("Expected float for key: $key")
            val f = rawVal.toFloat()
            if (!f.isFinite()) throw IllegalArgumentException("Non-finite float for key: $key")
            f
        }
        "string" -> rawVal as? String
            ?: throw IllegalArgumentException("Expected string for key: $key")
        "string_set" -> {
            if (rawVal !is JSONArray) throw IllegalArgumentException("Expected string_set array for key: $key")
            val set = LinkedHashSet<String>(rawVal.length())
            for (i in 0 until rawVal.length()) {
                val elem = rawVal.get(i) as? String
                    ?: throw IllegalArgumentException("Expected string element in string_set for key: $key")
                set.add(elem)
            }
            set
        }
        else -> throw IllegalArgumentException("Unsupported type '$type' for key: $key")
    }

    /**
     * Validates [json] strictly first; only if valid, replaces non-transient keys in [prefs]
     * and returns the count of restored preference entries.
     */
    fun importIntoPrefs(prefs: SharedPreferences, json: String): Result<Int> = runCatching {
        val parsed = parse(json)
        val editor = prefs.edit()
        for (existingKey in prefs.all.keys) {
            if (!isTransientKey(existingKey)) editor.remove(existingKey)
        }
        for ((k, v) in parsed) {
            when (v) {
                is Boolean -> editor.putBoolean(k, v)
                is Int -> editor.putInt(k, v)
                is Long -> editor.putLong(k, v)
                is Float -> editor.putFloat(k, v)
                is String -> editor.putString(k, v)
                is Set<*> -> editor.putStringSet(k, v.filterIsInstance<String>().toSet())
            }
        }
        if (!editor.commit()) throw IllegalStateException("Failed to commit restored preferences")
        Archive.invalidateCache()
        Spam.invalidateCache()
        Drafts.invalidateCache()
        ChatVault.invalidateCache()
        Stars.invalidateCache()
        parsed.size
    }
}

/**
 * Setup & Permissions Health Check for Sahl Messages.
 * Zero background polling — refreshed explicitly on SettingsActivity.onResume().
 */
object MessagesSetupHealth {
    const val REQ_ROLE_SMS = 64
    const val REQ_CORE_PERMS = 65
    const val REQ_NOTIF_PERM = 66

    val CORE_PERMISSIONS = arrayOf(
        Manifest.permission.READ_SMS,
        Manifest.permission.SEND_SMS,
        Manifest.permission.RECEIVE_SMS,
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.READ_PHONE_STATE
    )

    data class CheckItem(
        val id: String,
        val title: String,
        val subtitle: String,
        val ready: Boolean,
        val onFix: () -> Unit
    )

    class SetupDialogHandle(
        private val dialog: Dialog,
        private val renderFn: () -> Unit
    ) {
        val isShowing: Boolean get() = dialog.isShowing
        fun refresh() {
            if (dialog.isShowing) renderFn()
        }
        fun dismiss() {
            if (dialog.isShowing) dialog.dismiss()
        }
    }

    fun isDefaultSms(c: Context): Boolean {
        try {
            if (c.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true) return true
        } catch (_: Exception) { }
        return try {
            Telephony.Sms.getDefaultSmsPackage(c) == c.packageName
        } catch (_: Exception) { false }
    }

    fun areNotificationsReady(c: Context): Boolean {
        val enabled = try {
            c.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
        } catch (_: Exception) { false }
        val permGranted = if (Build.VERSION.SDK_INT >= 33) {
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return enabled && permGranted
    }

    fun isBatteryUnrestricted(c: Context): Boolean = try {
        c.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(c.packageName) == true
    } catch (_: Exception) { false }

    fun canScheduleExactAlarms(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            c.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
        } catch (_: Exception) { false }
    }

    fun areCorePermissionsGranted(c: Context): Boolean =
        CORE_PERMISSIONS.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Returns (readyCount, totalCount) across the 5 health checks. */
    fun summary(c: Context): Pair<Int, Int> {
        val checks = listOf(
            isDefaultSms(c),
            areNotificationsReady(c),
            isBatteryUnrestricted(c),
            canScheduleExactAlarms(c),
            areCorePermissionsGranted(c)
        )
        return checks.count { it } to checks.size
    }

    fun evaluate(
        activity: SahlActivity,
        ar: Boolean,
        askedNotifPerm: () -> Boolean,
        markAskedNotifPerm: () -> Unit,
        askedCorePerms: () -> Boolean,
        markAskedCorePerms: () -> Unit
    ): List<CheckItem> = listOf(
        CheckItem(
            id = "default_sms",
            title = if (ar) "تطبيق الرسائل الافتراضي" else "Default SMS App Role",
            subtitle = if (ar) "مطلوب لإرسال واستقبال وحذف الرسائل والأرشفة"
            else "Required to send, receive, mark read, and manage SMS/MMS",
            ready = isDefaultSms(activity),
            onFix = { fixDefaultSms(activity) }
        ),
        CheckItem(
            id = "notifications",
            title = if (ar) "الإشعارات" else "Notifications",
            subtitle = if (ar) "للرد السريع ونسخ رموز التحقق وAndroid Auto"
            else "For direct-reply, one-tap OTP copy, and Android Auto",
            ready = areNotificationsReady(activity),
            onFix = { fixNotifications(activity, askedNotifPerm, markAskedNotifPerm) }
        ),
        CheckItem(
            id = "battery",
            title = if (ar) "استثناء تحسين البطارية" else "Battery Optimization Exemption",
            subtitle = if (ar) "ضروري على أجهزة Honor/MagicOS لتنبيهات التسليم وصمت الصلاة والرسائل المجدولة"
            else "Critical on Honor/MagicOS for delivery alerts, prayer silence & scheduled SMS",
            ready = isBatteryUnrestricted(activity),
            onFix = { fixBattery(activity) }
        ),
        CheckItem(
            id = "exact_alarms",
            title = if (ar) "المنبهات الدقيقة (الرسائل المجدولة)" else "Exact Alarms (Scheduled SMS)",
            subtitle = if (ar) "يضمن إرسال الرسائل المجدولة في وقتها المحدد بالضبط"
            else "Ensures scheduled messages send on time without system delay",
            ready = canScheduleExactAlarms(activity),
            onFix = { fixExactAlarms(activity) }
        ),
        CheckItem(
            id = "core_perms",
            title = if (ar) "أذونات الرسائل وجهات الاتصال والشريحتين" else "Core SMS, Contacts & Dual-SIM Permissions",
            subtitle = if (ar) "قراءة وإرسال واستقبال الرسائل، جهات الاتصال، وحالة الشريحة"
            else "SMS send/receive/read, Contacts lookup, and Dual-SIM state",
            ready = areCorePermissionsGranted(activity),
            onFix = { fixCorePermissions(activity, askedCorePerms, markAskedCorePerms) }
        )
    )

    private fun fixDefaultSms(activity: SahlActivity) {
        try {
            val rm = activity.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS)) {
                @Suppress("DEPRECATION")
                activity.startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_SMS), REQ_ROLE_SMS)
                return
            }
        } catch (_: Exception) { }
        try {
            val i = Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, activity.packageName)
            @Suppress("DEPRECATION")
            activity.startActivityForResult(i, REQ_ROLE_SMS)
            return
        } catch (_: Exception) { }
        try {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        } catch (_: Exception) {
            openAppInfo(activity)
        }
    }

    private fun fixNotifications(
        activity: SahlActivity,
        askedNotifPerm: () -> Boolean,
        markAskedNotifPerm: () -> Unit
    ) {
        val permMissing = Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (permMissing && !askedNotifPerm()) {
            markAskedNotifPerm()
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF_PERM)
            return
        }
        try {
            val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            activity.startActivity(i)
        } catch (_: Exception) {
            openAppInfo(activity)
        }
    }

    private fun fixBattery(activity: SahlActivity) {
        try {
            activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
            openAppInfo(activity)
        }
    }

    private fun fixExactAlarms(activity: SahlActivity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${activity.packageName}"))
                )
                return
            } catch (_: Exception) { }
            try {
                activity.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM))
                return
            } catch (_: Exception) { }
        }
        openAppInfo(activity)
    }

    private fun fixCorePermissions(
        activity: SahlActivity,
        askedCorePerms: () -> Boolean,
        markAskedCorePerms: () -> Unit
    ) {
        val missing = CORE_PERMISSIONS.filter {
            activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty() && !askedCorePerms()) {
            markAskedCorePerms()
            activity.requestPermissions(missing.toTypedArray(), REQ_CORE_PERMS)
        } else {
            openAppInfo(activity)
        }
    }

    private fun openAppInfo(activity: SahlActivity) {
        try {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}"))
            )
        } catch (_: Exception) { }
    }

    fun showSetupDialog(
        activity: SahlActivity,
        ar: Boolean,
        askedNotifPerm: () -> Boolean,
        markAskedNotifPerm: () -> Unit,
        askedCorePerms: () -> Boolean,
        markAskedCorePerms: () -> Unit
    ): SetupDialogHandle {
        val d = Dialog(activity)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val dp = activity.dp
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(activity.col(R.color.card))
                val r = 26f * dp
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(activity.px(16), activity.px(10), activity.px(16), activity.px(18))
        }

        // Drag handle
        box.addView(
            View(activity).apply { background = activity.round(activity.col(R.color.line), 3f) },
            LinearLayout.LayoutParams(activity.px(36), activity.px(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = activity.px(12)
            }
        )

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.px(4), 0, activity.px(4), activity.px(10))
        }
        val titleView = activity.text(
            if (ar) "الإعداد والأذونات" else "Setup & Permissions",
            18f,
            activity.col(R.color.emerald),
            true
        )
        val summaryBadge = activity.text("", 12.5f, activity.col(R.color.ok), true).apply {
            setPadding(activity.px(10), activity.px(4), activity.px(10), activity.px(4))
        }
        headerRow.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        headerRow.addView(summaryBadge)
        box.addView(headerRow)

        val listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity).apply { addView(listBox) }
        box.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val closeBtn = activity.pillButton(
            if (ar) "إغلاق" else "Close",
            PillStyle.TONAL
        ) { d.dismiss() }
        box.addView(closeBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.px(12) })

        fun render() {
            val items = evaluate(activity, ar, askedNotifPerm, markAskedNotifPerm, askedCorePerms, markAskedCorePerms)
            val readyCount = items.count { it.ready }
            val allReady = readyCount == items.size

            summaryBadge.text = if (allReady) {
                if (ar) "جاهز $readyCount/${items.size}" else "$readyCount/${items.size} Ready"
            } else {
                if (ar) "يحتاج إعداد $readyCount/${items.size}" else "$readyCount/${items.size} Ready"
            }
            summaryBadge.setTextColor(activity.col(if (allReady) R.color.ok else R.color.warn_fg))
            summaryBadge.background = activity.round(
                activity.col(if (allReady) R.color.tonal else R.color.warn_bg),
                12f
            )

            listBox.removeAllViews()
            for ((idx, item) in items.withIndex()) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = activity.round(activity.col(R.color.bg), 16f, activity.col(R.color.line))
                    setPadding(activity.px(12), activity.px(11), activity.px(12), activity.px(11))
                }

                val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                left.addView(activity.text(item.title, 14.5f, activity.col(R.color.text), true))
                left.addView(
                    activity.text(item.subtitle, 12f, activity.col(R.color.sub)).apply {
                        setPadding(0, activity.px(2), 0, activity.px(6))
                    }
                )
                val pill = activity.text(
                    if (item.ready) (if (ar) "جاهز" else "Ready") else (if (ar) "يحتاج إعداد" else "Needs setup"),
                    11.5f,
                    activity.col(if (item.ready) R.color.ok else R.color.warn_fg),
                    true
                ).apply {
                    background = activity.round(
                        activity.col(if (item.ready) R.color.tonal else R.color.warn_bg),
                        10f
                    )
                    setPadding(activity.px(9), activity.px(3), activity.px(9), activity.px(3))
                }
                left.addView(pill, LinearLayout.LayoutParams(-2, -2))

                row.addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = activity.px(10) })

                if (!item.ready) {
                    val fixBtn = activity.pillButton(
                        if (ar) "إصلاح" else "Fix",
                        PillStyle.PRIMARY,
                        compact = true
                    ) { item.onFix() }
                    row.addView(fixBtn, LinearLayout.LayoutParams(-2, -2))
                }

                listBox.addView(
                    row,
                    LinearLayout.LayoutParams(-1, -2).apply {
                        if (idx > 0) topMargin = activity.px(8)
                    }
                )
            }
        }

        render()

        d.setContentView(box)
        val baseL = box.paddingLeft
        val baseT = box.paddingTop
        val baseR = box.paddingRight
        val baseB = box.paddingBottom
        box.setOnApplyWindowInsetsListener { v, insets ->
            val (il, ir, ib) = if (Build.VERSION.SDK_INT >= 30) {
                val ins = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime()
                )
                intArrayOf(ins.left, ins.right, ins.bottom)
            } else {
                @Suppress("DEPRECATION")
                intArrayOf(insets.systemWindowInsetLeft, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            v.setPadding(baseL + il, baseT, baseR + ir, baseB + ib)
            insets
        }
        d.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(0))
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            w.setGravity(Gravity.BOTTOM)
            w.attributes = w.attributes.apply { windowAnimations = android.R.style.Animation_InputMethod }
            if (Build.VERSION.SDK_INT in 30..34) {
                @Suppress("DEPRECATION")
                w.setDecorFitsSystemWindows(false)
            }
        }
        d.show()
        box.requestApplyInsets()
        return SetupDialogHandle(d, ::render)
    }
}
