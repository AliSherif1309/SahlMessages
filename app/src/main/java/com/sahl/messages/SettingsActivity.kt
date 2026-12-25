package com.sahl.messages

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : SahlActivity() {
    companion object {
        private const val REQ_EXPORT_SETTINGS = 62
        private const val REQ_IMPORT_SETTINGS = 63
    }

    private lateinit var body: LinearLayout
    private var defaultSmsStatusView: TextView? = null
    private var setupBadge: TextView? = null
    private var setupDialog: MessagesSetupHealth.SetupDialogHandle? = null
    private var askedNotifPerm = false
    private var askedCorePerms = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col(R.color.bg)) }
        root.addView(header(getString(R.string.settings), true))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), px(4), px(16), px(32)) }
        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val p = Sahl.prefs(this)
        val ar = resources.configuration.locales[0].language == "ar"

        // 1. General & Appearance
        val general = sectionCard(if (ar) "عام والمظهر" else "General & Appearance", first = true)
        addChoiceRow(
            general,
            getString(R.string.language),
            listOf("system" to getString(R.string.system), "ar" to "العربية", "en" to "English"),
            "lang"
        )
        general.addView(divider())
        addChoiceRow(
            general,
            getString(R.string.theme),
            listOf("system" to getString(R.string.system), "light" to getString(R.string.light), "dark" to getString(R.string.dark)),
            "theme"
        )
        general.addView(divider())
        val isDef = Sms.isDefault(this)
        val defStatus = text(
            getString(if (isDef) R.string.is_default else R.string.make_default),
            13f,
            col(if (isDef) R.color.emerald else R.color.warn_fg),
            isDef
        ).apply { setPadding(0, px(3), 0, 0) }
        defaultSmsStatusView = defStatus
        val defRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(10), px(4), px(8))
            addView(text(getString(R.string.default_sms), 15f, col(R.color.text)))
            addView(defStatus)
        }
        general.addView(defRow)
        general.addView(divider())
        val (setupRow, sBadge) = pickerRow(
            if (ar) "الإعداد والأذونات" else "Setup & Permissions",
            ""
        ) {
            setupDialog?.dismiss()
            setupDialog = MessagesSetupHealth.showSetupDialog(
                activity = this,
                ar = ar,
                askedNotifPerm = { askedNotifPerm },
                markAskedNotifPerm = { askedNotifPerm = true },
                askedCorePerms = { askedCorePerms },
                markAskedCorePerms = { askedCorePerms = true }
            )
        }
        setupBadge = sBadge
        general.addView(setupRow)
        refreshSetupHealth()

        // 2. Messaging & Privacy
        val messaging = sectionCard(if (ar) "الرسائل والخصوصية" else "Messaging & Privacy")
        messaging.addView(text(getString(R.string.my_numbers), 14f, col(R.color.text), true).apply {
            setPadding(px(4), px(4), px(4), px(2))
        })
        messaging.addView(text(getString(R.string.my_numbers_hint), 12.5f, col(R.color.sub)).apply {
            setPadding(px(4), 0, px(4), px(8))
        })
        messaging.addView(EditText(this).apply {
            setText(p.getString("my_numbers", ""))
            inputType = InputType.TYPE_CLASS_PHONE
            textSize = 15.5f
            typeface = font
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.sub))
            hint = "55xxxxxx, 33xxxxxx"
            background = round(col(R.color.tonal), 14f, col(R.color.line))
            setPadding(px(14), px(11), px(14), px(11))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { p.edit().putString("my_numbers", s?.toString() ?: "").apply() }
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
        messaging.addView(divider())
        messaging.addView(toggleRow(getString(R.string.set_hide), p.getBoolean("hide_previews", false)) { on ->
            p.edit().putBoolean("hide_previews", on).apply()
        })
        messaging.addView(divider())
        messaging.addView(toggleRow(getString(R.string.set_undo), p.getBoolean("undo_send", true)) { on ->
            p.edit().putBoolean("undo_send", on).apply()
        })
        messaging.addView(divider())
        messaging.addView(toggleRow(getString(R.string.set_delivery), p.getBoolean("delivery", true)) { on ->
            p.edit().putBoolean("delivery", on).apply()
        })
        messaging.addView(divider())
        messaging.addView(toggleRow(getString(R.string.set_align_vault), p.getBoolean("align_contacts_vault", true)) { on ->
            p.edit().putBoolean("align_contacts_vault", on).apply()
        })

        // 3. Automation & Smart Features
        val automation = sectionCard(if (ar) "الأتمتة والميزات الذكية" else "Automation & Smart Features")
        automation.addView(toggleRow(getString(R.string.set_prayer_silence), p.getBoolean("prayer_silence", false)) { on ->
            p.edit().putBoolean("prayer_silence", on).apply()
        })
        automation.addView(divider())
        automation.addView(
            toggleRow(
                getString(R.string.set_gentle_remembrance),
                p.getBoolean(SahlPrayerStateClient.PREF_GENTLE_REMEMBRANCE, true),
                getString(R.string.set_gentle_remembrance_sub)
            ) { on ->
                p.edit().putBoolean(SahlPrayerStateClient.PREF_GENTLE_REMEMBRANCE, on).apply()
            }
        )
        automation.addView(divider())
        val otpOpts = listOf(0 to getString(R.string.otp_off), 1 to getString(R.string.otp_1h), 24 to getString(R.string.otp_24h))
        var curOtp = Prefs.cleanCodesHours(this)
        var otpBadge: TextView? = null
        val (otpRow, badge) = pickerRow(
            getString(R.string.otp_auto_delete),
            otpOpts.firstOrNull { it.first == curOtp }?.second ?: getString(R.string.otp_off)
        ) {
            choiceSheet(getString(R.string.otp_auto_delete), otpOpts, curOtp) { hrs ->
                curOtp = hrs
                p.edit().putInt("otp_clean_hours", hrs).putBoolean("clean_codes", hrs > 0).apply()
                otpBadge?.text = otpOpts.firstOrNull { it.first == hrs }?.second ?: getString(R.string.otp_off)
            }
        }
        otpBadge = badge
        automation.addView(otpRow)
        automation.addView(divider())
        val smartBtns = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(10), 0, px(2))
        }
        smartBtns.addView(
            pillButton(getString(R.string.spam_rules), PillStyle.TONAL) {
                startActivity(Intent(this@SettingsActivity, SpamRulesActivity::class.java))
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) }
        )
        smartBtns.addView(
            pillButton(getString(R.string.scheduled_messages), PillStyle.TONAL) {
                startActivity(Intent(this@SettingsActivity, ScheduledActivity::class.java))
            },
            LinearLayout.LayoutParams(-1, -2)
        )
        automation.addView(smartBtns)

        // 4. Backup & Updates
        val backupUpdates = sectionCard(if (ar) "النسخ الاحتياطي والتحديثات" else "Backup & Updates")
        backupUpdates.addView(text(getString(R.string.backup), 14f, col(R.color.text), true).apply {
            setPadding(px(4), px(4), px(4), px(2))
        })
        backupUpdates.addView(text(getString(R.string.backup_hint), 12.5f, col(R.color.sub)).apply {
            setPadding(px(4), 0, px(4), px(10))
        })
        backupUpdates.addView(
            pillButton(getString(R.string.backup_export), PillStyle.PRIMARY) {
                try {
                    startActivityForResult(
                        Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/json")
                            .putExtra(Intent.EXTRA_TITLE, "SahlMessages-" + java.time.LocalDate.now() + ".json"),
                        60
                    )
                } catch (_: Exception) { }
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) }
        )
        backupUpdates.addView(
            pillButton(getString(R.string.backup_import), PillStyle.OUTLINED) {
                try {
                    startActivityForResult(
                        Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*"),
                        61
                    )
                } catch (_: Exception) { }
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) }
        )
        backupUpdates.addView(divider())
        backupUpdates.addView(text(if (ar) "إعدادات التطبيق والقواعد (JSON)" else "App Settings & Rules (JSON)", 14f, col(R.color.text), true).apply {
            setPadding(px(4), px(10), px(4), px(2))
        })
        backupUpdates.addView(
            text(
                if (ar) "نسخ احتياطي واستعادة التثبيت والكتم والأرشفة وقواعد البريد المزعج والمقتطفات والإعدادات"
                else "Export or restore pins, mute, archive, spam rules, snippets, starred items & app settings",
                12.5f,
                col(R.color.sub)
            ).apply { setPadding(px(4), 0, px(4), px(10)) }
        )
        backupUpdates.addView(
            pillButton(if (ar) "تصدير إعدادات التطبيق والقواعد (JSON)" else "Export App Settings & Rules (JSON)", PillStyle.TONAL) {
                try {
                    startActivityForResult(
                        Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/json")
                            .putExtra(Intent.EXTRA_TITLE, MessagesBackup.DEFAULT_FILE_NAME),
                        REQ_EXPORT_SETTINGS
                    )
                } catch (_: Exception) { }
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) }
        )
        backupUpdates.addView(
            pillButton(if (ar) "استيراد إعدادات التطبيق والقواعد (JSON)" else "Import App Settings & Rules (JSON)", PillStyle.OUTLINED) {
                try {
                    startActivityForResult(
                        Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*")
                            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "*/*")),
                        REQ_IMPORT_SETTINGS
                    )
                } catch (_: Exception) { }
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) }
        )
        backupUpdates.addView(divider())
        val verRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), px(10), px(4), px(8))
            addView(text(getString(R.string.version, BuildConfig.VERSION_NAME), 14f, col(R.color.sub)), LinearLayout.LayoutParams(0, -2, 1f))
            addView(View(this@SettingsActivity).apply { background = oval(col(R.color.gold)) }, LinearLayout.LayoutParams(px(7), px(7)))
        }
        backupUpdates.addView(verRow)
        lateinit var updateBtn: TextView
        updateBtn = pillButton(getString(R.string.check_updates), PillStyle.TONAL) { checkUpdates(updateBtn) }
        backupUpdates.addView(updateBtn, LinearLayout.LayoutParams(-1, -2))

        // Sahl Suite strip
        val union = sectionCard(getString(R.string.union))
        union.addView(text(getString(R.string.union_desc), 13.5f, col(R.color.sub)).apply {
            setPadding(px(4), px(2), px(4), px(4))
        })
        union.addView(SahlUnionApps.strip(this))
    }

    override fun onResume() {
        super.onResume()
        refreshSetupHealth()
        Updater.resumeInstall(this)
    }

    override fun onDestroy() {
        setupDialog?.dismiss()
        setupDialog = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetupHealth()
    }

    private fun refreshSetupHealth() {
        val ar = resources.configuration.locales[0].language == "ar"
        val isDef = Sms.isDefault(this)
        defaultSmsStatusView?.apply {
            text = getString(if (isDef) R.string.is_default else R.string.make_default)
            setTextColor(col(if (isDef) R.color.emerald else R.color.warn_fg))
        }
        val (ready, total) = MessagesSetupHealth.summary(this)
        val allReady = ready == total
        setupBadge?.apply {
            text = if (allReady) {
                if (ar) "جاهز $ready/$total" else "$ready/$total Ready"
            } else {
                if (ar) "يحتاج إعداد $ready/$total" else "$ready/$total Needs setup"
            }
            setTextColor(col(if (allReady) R.color.ok else R.color.warn_fg))
            background = round(
                col(if (allReady) R.color.tonal else R.color.warn_bg),
                14f,
                col(if (allReady) R.color.line else R.color.warn_fg)
            )
        }
        setupDialog?.refresh()
    }

    @Deprecated("Activity result")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == MessagesSetupHealth.REQ_ROLE_SMS) {
            refreshSetupHealth()
            return
        }
        val uri = data?.data ?: return
        if (res != RESULT_OK) return
        val ar = resources.configuration.locales[0].language == "ar"
        when (req) {
            REQ_EXPORT_SETTINGS -> {
                runBg(
                    work = {
                        try {
                            val prefs = Sahl.prefs(this)
                            val json = MessagesBackup.exportPrefs(prefs)
                            val count = MessagesBackup.parse(json).size
                            val ok = contentResolver.openOutputStream(uri)?.use {
                                it.write(json.toByteArray(Charsets.UTF_8))
                                true
                            } ?: false
                            if (ok) count else -1
                        } catch (_: Exception) { -1 }
                    },
                    onUi = { n ->
                        val msg = when {
                            n < 0 -> getString(R.string.backup_failed)
                            ar -> "تم تصدير $n من الإعدادات والقواعد"
                            else -> "Exported $n app settings & rules"
                        }
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    }
                )
            }
            REQ_IMPORT_SETTINGS -> {
                runBg(
                    work = {
                        try {
                            val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                                ?: return@runBg null
                            val parsed = MessagesBackup.parse(raw)
                            raw to parsed.size
                        } catch (_: Exception) { null }
                    },
                    onUi = { preview ->
                        if (preview == null) {
                            Toast.makeText(
                                this,
                                if (ar) "ملف النسخة الاحتياطية غير صالح أو غير متوافق" else "Invalid or incompatible settings backup file",
                                Toast.LENGTH_LONG
                            ).show()
                            return@runBg
                        }
                        val (rawJson, count) = preview
                        sahlAlertDialog(
                            title = if (ar) "استيراد الإعدادات والقواعد؟" else "Import App Settings & Rules?",
                            message = if (ar) "سيتم استعادة $count من الإعدادات والقواعد من هذا الملف واستبدال الإعدادات الحالية."
                            else "Restore $count settings & rules from this backup? Existing app settings and rules will be replaced.",
                            positiveText = if (ar) "استعادة" else "Restore",
                            negativeText = getString(R.string.cancel),
                            onPositive = {
                                val prevLang = Sahl.prefs(this).getString("lang", "system")
                                val prevTheme = Sahl.prefs(this).getString("theme", "system")
                                runBg(
                                    work = { MessagesBackup.importIntoPrefs(Sahl.prefs(this), rawJson) },
                                    onUi = { result ->
                                        result.onSuccess { restored ->
                                            Toast.makeText(
                                                this,
                                                if (ar) "تمت استعادة $restored من الإعدادات والقواعد"
                                                else "Restored $restored app settings & rules",
                                                Toast.LENGTH_LONG
                                            ).show()
                                            val newLang = Sahl.prefs(this).getString("lang", "system")
                                            val newTheme = Sahl.prefs(this).getString("theme", "system")
                                            if (newLang != prevLang || newTheme != prevTheme) {
                                                finishAffinity()
                                                startActivity(Intent(this, MainActivity::class.java))
                                            } else {
                                                recreate()
                                            }
                                        }.onFailure {
                                            Toast.makeText(this, getString(R.string.backup_failed), Toast.LENGTH_LONG).show()
                                        }
                                    }
                                )
                            }
                        )
                    }
                )
            }
            60, 61 -> {
                if (req == 61 && !Sms.isDefault(this)) { toast(R.string.make_default); return }
                runBg(
                    work = {
                        try {
                            if (req == 60) contentResolver.openOutputStream(uri)?.use { Backup.export(this, it) } ?: 0
                            else contentResolver.openInputStream(uri)?.use { Backup.import(this, it) } ?: 0
                        } catch (_: Exception) { -1 }
                    },
                    onUi = { n ->
                        Toast.makeText(
                            this,
                            if (n < 0) getString(R.string.backup_failed)
                            else getString(if (req == 60) R.string.backup_done else R.string.restore_done, n),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                )
            }
        }
    }

    private fun sectionCard(title: String, first: Boolean = false): LinearLayout {
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(px(6), if (first) px(6) else px(16), px(6), px(6))
            addView(View(this@SettingsActivity).apply {
                background = oval(col(R.color.gold))
            }, LinearLayout.LayoutParams(px(7), px(7)).apply { marginEnd = px(8) })
            addView(text(title, 13.5f, col(R.color.emerald), true))
        }
        body.addView(hdr)
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(col(R.color.card), 22f, col(R.color.line))
            setPadding(px(14), px(10), px(14), px(12))
        }
        body.addView(c, LinearLayout.LayoutParams(-1, -2))
        return c
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(col(R.color.line))
        layoutParams = LinearLayout.LayoutParams(-1, px(1)).apply {
            topMargin = px(2)
            bottomMargin = px(2)
        }
    }

    private fun addChoiceRow(parent: LinearLayout, title: String, options: List<Pair<String, String>>, key: String) {
        val p = Sahl.prefs(this)
        val cur = p.getString(key, "system") ?: "system"
        val curLabel = options.firstOrNull { it.first == cur }?.second ?: options.first().second
        val (row, _) = pickerRow(title, curLabel) {
            choiceSheet(title, options, cur) { v ->
                if (v == p.getString(key, "system")) return@choiceSheet
                p.edit().putString(key, v).commit()
                // Restart so the new language / theme applies everywhere
                finishAffinity()
                startActivity(Intent(this, MainActivity::class.java))
            }
        }
        parent.addView(row)
    }

    private fun checkUpdates(btn: TextView) {
        btn.isEnabled = false
        btn.alpha = 0.6f
        btn.text = getString(R.string.checking)
        Thread {
            val result = Updater.check()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                btn.isEnabled = true
                btn.alpha = 1f
                btn.text = getString(R.string.check_updates)
                result.fold({ r ->
                    if (r == null) toast(R.string.up_to_date) else Updater.offer(this, r)
                }, { toast(R.string.update_error) })
            }
        }.start()
    }
}
