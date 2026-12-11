package com.sahl.messages

import android.app.Notification
import android.content.Context
import android.view.View
import android.widget.RemoteViews

internal object SahlNotif {
    const val EMERALD = 0xFF0B5D4B.toInt()
    const val GOLD = 0xFFF5C84C.toInt()

    fun apply(@Suppress("UNUSED_PARAMETER") ctx: Context, b: Notification.Builder): Notification.Builder =
        b.setSmallIcon(R.drawable.ic_sahl_notif)
            .setColor(EMERALD)

    fun applyOtp(
        ctx: Context,
        w: Context,
        b: Notification.Builder,
        sender: String,
        code: String,
        snippet: String,
    ): Notification.Builder {
        val badge = w.getString(R.string.otp_badge)
        val collapsed = RemoteViews(ctx.packageName, R.layout.sahl_notif_otp_collapsed).apply {
            setTextViewText(R.id.sahl_otp_badge, badge)
            setTextViewText(R.id.sahl_otp_sender, sender)
            setTextViewText(R.id.sahl_otp_code, code)
        }
        val cleanSnippet = snippet.replace(Regex("\\s+"), " ").trim()
        val expanded = RemoteViews(ctx.packageName, R.layout.sahl_notif_otp_expanded).apply {
            setTextViewText(R.id.sahl_otp_badge, badge)
            setTextViewText(R.id.sahl_otp_sender, sender)
            setTextViewText(R.id.sahl_otp_code, code)
            if (cleanSnippet.isNotEmpty()) {
                setTextViewText(R.id.sahl_otp_snippet, cleanSnippet)
                setViewVisibility(R.id.sahl_otp_snippet, View.VISIBLE)
            } else {
                setViewVisibility(R.id.sahl_otp_snippet, View.GONE)
            }
        }
        return apply(ctx, b)
            .setContentTitle(sender)
            .setContentText(snippet)
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(collapsed)
            .setCustomBigContentView(expanded)
    }
}
