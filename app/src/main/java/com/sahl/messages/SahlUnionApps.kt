package com.sahl.messages

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt

/** Installed Union members advertise their launcher and localized short label. */
object SahlUnionApps {
    const val ACTION = "com.sahl.action.UNION_APP"
    private const val SHORT_LABEL = "com.sahl.union.short_label"
    private const val ORDER = "com.sahl.union.order"

    private data class Legacy(val pkg: String, val label: Int, val order: Int)
    private val legacy = listOf(
        Legacy("com.sahl.phone", R.string.union_short_phone, 10),
        Legacy("com.sahl.contacts", R.string.union_short_contacts, 20),
        Legacy("com.sahl.messages", R.string.union_short_messages, 30),
        Legacy("com.sahl.camera", R.string.union_short_camera, 40),
        Legacy("com.sahl.gallery", R.string.union_short_gallery, 50),
        Legacy("com.sahl.adhan", R.string.union_short_adhan, 60),
        Legacy("com.sahl.tasks", R.string.union_short_tasks, 70),
        Legacy("com.sahl.voice", R.string.union_short_voice, 80),
        Legacy("com.sahl.tools", R.string.union_short_tools, 90),
        Legacy("com.sahl.pdf", R.string.union_short_pdf, 100),
        Legacy("com.sahl.files", R.string.union_short_files, 110),
        Legacy("com.sahl.home", R.string.union_short_home, 120),
        Legacy("com.sahl.qibla", R.string.union_short_qibla, 130),
        Legacy("com.sahl.sync", R.string.union_short_sync, 140),
        Legacy("com.aly.sahlpdf", R.string.union_short_pdf, 100),
        Legacy("com.aly.trueqibla", R.string.union_short_qibla, 130),
        Legacy("com.aly.sahlsync", R.string.union_short_sync, 140)
    )

    internal data class Member(val pkg: String, val label: String, val order: Int)
    private data class Entry(val member: Member, val icon: Drawable, val intent: Intent)

    internal fun sortedMembers(discovered: List<Member>, fallback: List<Member>, self: String, locale: Locale): List<Member> {
        val collator = Collator.getInstance(locale)
        return (discovered + fallback)
            .filter { it.pkg != self }
            .distinctBy { it.pkg }
            .sortedWith(compareBy<Member> { it.order }.thenComparator { a, b ->
                collator.compare(a.label, b.label)
            }.thenBy { it.pkg })
    }

    @Suppress("DEPRECATION")
    fun strip(c: Context, textColor: Int = c.getColor(R.color.sub)): View {
        val pm = c.packageManager
        val density = c.resources.displayMetrics.density
        fun px(dp: Float) = (dp * density).roundToInt()
        val locale = c.resources.configuration.locales[0]
        val query = Intent(ACTION).addCategory(Intent.CATEGORY_DEFAULT)
        val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_DEFAULT_ONLY
        val resolved = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        } else {
            pm.queryIntentActivities(query, flags)
        }

        val discovered = resolved.sortedBy { it.activityInfo.name }.mapNotNull { ri ->
            val ai = ri.activityInfo
            if (ai.packageName == c.packageName || !ai.exported || !ai.enabled) return@mapNotNull null
            try {
                val known = legacy.firstOrNull { it.pkg == ai.packageName }
                val meta = ai.metaData
                val value = meta?.get(SHORT_LABEL)
                val label = when (value) {
                    is Int -> runCatching {
                        pm.getResourcesForApplication(ai.applicationInfo).let { remote ->
                            val config = android.content.res.Configuration(remote.configuration)
                            config.setLocale(locale)
                            c.createPackageContext(ai.packageName, 0).createConfigurationContext(config).resources.getString(value)
                        }
                    }.getOrNull()
                    is String -> value
                    else -> null
                }?.takeIf { it.isNotBlank() } ?: known?.let { c.getString(it.label) }
                    ?: ri.loadLabel(pm).toString().removePrefix("Sahl ").removePrefix("سهل ").trim()
                Entry(
                    Member(ai.packageName, label, meta?.getInt(ORDER, known?.order ?: Int.MAX_VALUE) ?: known?.order ?: Int.MAX_VALUE),
                    ri.loadIcon(pm),
                    Intent(query).setComponent(ComponentName(ai.packageName, ai.name))
                )
            } catch (_: Exception) { null }
        }
        val fallback = legacy.mapNotNull { app ->
            if (app.pkg == c.packageName || discovered.any { it.member.pkg == app.pkg }) return@mapNotNull null
            try {
                val launch = pm.getLaunchIntentForPackage(app.pkg) ?: return@mapNotNull null
                Entry(Member(app.pkg, c.getString(app.label), app.order), pm.getApplicationIcon(app.pkg), launch)
            } catch (_: Exception) { null }
        }
        val entries = (discovered + fallback).groupBy { it.member.pkg }
        val members = sortedMembers(discovered.map { it.member }, fallback.map { it.member }, c.packageName, locale)
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(10f), 0, px(4f))
        }
        for (member in members) {
            val entry = entries.getValue(member.pkg).first()
            val item = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(px(6f), px(4f), px(6f), px(4f))
                isFocusable = true
                contentDescription = member.label
                setOnClickListener { runCatching { c.startActivity(entry.intent) } }
            }
            val tile = FrameLayout(c).apply {
                background = GradientDrawable().apply {
                    setColor(Color.rgb(14, 77, 59))
                    cornerRadius = px(14f).toFloat()
                    setStroke(px(1.5f).coerceAtLeast(1), Color.rgb(212, 163, 89))
                }
                addView(ImageView(c).apply {
                    setImageDrawable(entry.icon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, FrameLayout.LayoutParams(px(40f), px(40f), Gravity.CENTER))
            }
            item.addView(tile, LinearLayout.LayoutParams(px(56f), px(56f)))
            item.addView(TextView(c).apply {
                text = member.label
                textSize = 11f
                typeface = c.resources.getFont(R.font.thmanyah)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                setPadding(0, px(4f), 0, 0)
            }, LinearLayout.LayoutParams(-2, -2))
            row.addView(item, LinearLayout.LayoutParams(-2, -2))
        }
        if (members.isEmpty()) row.addView(TextView(c).apply {
            text = c.getString(R.string.union_empty)
            typeface = c.resources.getFont(R.font.thmanyah)
            setTextColor(textColor)
            textSize = 12f
        })
        return HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }
}
