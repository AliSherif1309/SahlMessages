package com.sahl.messages

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject

/** Pinned and muted conversations. */
object Prefs {
    private fun set(c: Context, k: String) = Sahl.prefs(c).getStringSet(k, null)?.toSet() ?: emptySet()
    private fun toggle(c: Context, k: String, id: Long) {
        val s = set(c, k).toMutableSet(); val v = id.toString()
        if (v in s) s.remove(v) else s.add(v)
        Sahl.prefs(c).edit().putStringSet(k, s).apply()
    }
    private fun setAll(c: Context, k: String, ids: Collection<Long>, on: Boolean) {
        val s = set(c, k).toMutableSet()
        for (id in ids) if (on) s.add(id.toString()) else s.remove(id.toString())
        Sahl.prefs(c).edit().putStringSet(k, s).apply()
    }
    fun pinned(c: Context, thread: Long) = thread.toString() in set(c, "pinned")
    fun muted(c: Context, thread: Long) = thread.toString() in set(c, "muted")
    fun togglePin(c: Context, thread: Long) = toggle(c, "pinned", thread)
    fun toggleMute(c: Context, thread: Long) = toggle(c, "muted", thread)
    fun setPinned(c: Context, threads: Collection<Long>, on: Boolean) = setAll(c, "pinned", threads, on)
    fun setMuted(c: Context, threads: Collection<Long>, on: Boolean) = setAll(c, "muted", threads, on)
    fun setHiddenChat(c: Context, threads: Collection<Long>, on: Boolean) = setAll(c, "hidden_chats", threads, on)
    fun deliveryReports(c: Context) = Sahl.prefs(c).getBoolean("delivery", true)
    fun undoSend(c: Context) = Sahl.prefs(c).getBoolean("undo_send", true)
    fun cleanCodes(c: Context) = Sahl.prefs(c).getBoolean("clean_codes", false)
    fun cleanCodesHours(c: Context): Int {
        val h = Sahl.prefs(c).getInt("otp_clean_hours", -1)
        return if (h >= 0) h else if (cleanCodes(c)) 24 else 0
    }
    /** Hide message text in notifications (for everyone, or just some chats). */
    fun hideAll(c: Context) = Sahl.prefs(c).getBoolean("hide_previews", false)
    fun hiddenChat(c: Context, thread: Long) = thread.toString() in set(c, "hidden_chats")
    fun toggleHiddenChat(c: Context, thread: Long) = toggle(c, "hidden_chats", thread)
    fun hidden(c: Context, thread: Long, address: String? = null): Boolean {
        if (hideAll(c) || hiddenChat(c, thread) || ChatVault.isLockedThread(c, thread)) return true
        if (!address.isNullOrBlank() && ChatVault.alignContactsVault(c)) {
            val hiddenLookups = ChatVault.contactsVaultLookups(c)
            if (hiddenLookups.isNotEmpty()) {
                val lk = Names.info(c, address).lookup
                if (!lk.isNullOrEmpty() && lk in hiddenLookups) return true
            }
        }
        return false
    }
    fun lastSub(c: Context, thread: Long): Int = if (thread > 0L) Sahl.prefs(c).getInt("sub_t_$thread", -1) else -1
    fun setLastSub(c: Context, thread: Long, subId: Int) {
        if (thread > 0L && subId >= 0) Sahl.prefs(c).edit().putInt("sub_t_$thread", subId).apply()
    }
}

/** Smart inbox: sorts conversations into Personal, Codes, Banks and Offers. */
object Category {
    const val PERSONAL = 0; const val CODES = 1; const val BANKS = 2; const val OFFERS = 3
    private val bank = Regex("(bank|qnb|cbq|qiib|qib|dukhan|doha ?bank|ahli|masraf|rayan|hsbc|debit|credit|card|account|a/c|transaction|purchase|withdraw|balance|qar|salary|transfer|بنك|مصرف|بطاقه|حساب|مبلغ|رصيد|خصم|ايداع|تحويل|شراء|ريال)")
    private val promo = Regex("(offer|discount|% ?off|sale|deal|promo|win|free|bonus|subscribe|unsubscribe|stop|عرض|خصم|تخفيض|مجان|اربح|اشترك|باقه|هديه)")

    fun of(address: String, body: String, inContacts: Boolean): Int {
        val t = Norm.text(body)
        if (Sms.otp(body) != null) return CODES
        if (inContacts) return PERSONAL
        val alpha = address.any { it.isLetter() }
        if (bank.containsMatchIn(t) || bank.containsMatchIn(Norm.text(address))) return BANKS
        if (alpha || promo.containsMatchIn(t)) return OFFERS
        return PERSONAL
    }
}

/** Send later. */
object Scheduled {
    private const val MAX_RETRIES = 3
    data class Item(val id: Long, val address: String, val body: String, val at: Long, val sub: Int, val retries: Int = 0)

    fun all(c: Context): List<Item> {
        val a = try { JSONArray(Sahl.prefs(c).getString("scheduled", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Item(it.getLong("id"), it.getString("a"), it.getString("b"), it.getLong("t"), it.optInt("s", -1), it.optInt("r", 0))
        }
    }
    private fun save(c: Context, l: List<Item>) = Sahl.prefs(c).edit().putString("scheduled",
        JSONArray(l.map {
            JSONObject().put("id", it.id).put("a", it.address).put("b", it.body).put("t", it.at).put("s", it.sub).put("r", it.retries)
        }).toString()).apply()

    fun forThread(c: Context, address: String) = all(c).filter { Norm.phoneKey(it.address) == Norm.phoneKey(address) }

    private fun scheduleAlarm(c: Context, id: Long, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val p = pi(c, id)
        val canExact = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            try { am.canScheduleExactAlarms() } catch (_: Exception) { false }
        } else true
        try {
            if (canExact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
        }
    }

    fun add(c: Context, address: String, body: String, at: Long, sub: Int) {
        val item = Item(System.currentTimeMillis(), address, body, at, sub)
        save(c, all(c) + item)
        scheduleAlarm(c, item.id, at)
    }

    fun cancel(c: Context, id: Long) {
        save(c, all(c).filter { it.id != id })
        c.getSystemService(AlarmManager::class.java)?.cancel(pi(c, id))
    }

    fun update(c: Context, id: Long, newBody: String, newAt: Long) {
        val b = newBody.trim()
        if (b.isEmpty()) return
        c.getSystemService(AlarmManager::class.java)?.cancel(pi(c, id))
        save(c, all(c).map { if (it.id == id) it.copy(body = b, at = newAt, retries = 0) else it })
        scheduleAlarm(c, id, newAt)
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        for (item in all(c)) {
            if (item.at <= now + 30_000) sendDue(c)
            else scheduleAlarm(c, item.id, item.at)
        }
    }

    private fun pi(c: Context, id: Long) = PendingIntent.getBroadcast(c, (id % 1_000_000).toInt(),
        Intent(c, ScheduledReceiver::class.java).putExtra("id", id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun sendDue(c: Context) {
        val now = System.currentTimeMillis()
        val (due, later) = all(c).partition { it.at <= now + 30_000 }
        if (due.isEmpty()) return
        val keep = later.toMutableList()
        for (i in due) {
            val ok = try { Sms.send(c, i.address, i.body, i.sub) } catch (_: Exception) { false }
            if (!ok && i.retries < MAX_RETRIES) {
                val retryAt = now + 2 * 60_000L
                val updated = i.copy(at = retryAt, retries = i.retries + 1)
                keep.add(updated)
                scheduleAlarm(c, updated.id, retryAt)
            }
        }
        save(c, keep)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val act = intent.action ?: return
        if (act == Intent.ACTION_BOOT_COMPLETED ||
            act == "android.intent.action.QUICKBOOT_POWERON" ||
            act == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val pending = goAsync()
            Thread {
                try { Scheduled.rescheduleAll(c) } finally { pending.finish() }
            }.start()
        }
    }
}

class ScheduledReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val pending = goAsync()
        Thread { try { Scheduled.sendDue(c) } finally { pending.finish() } }.start()
    }
}

/** "Delivered" ticks. */
class DeliveredReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val uri = intent.data ?: return
        try {
            c.contentResolver.update(uri, ContentValues().apply { put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_COMPLETE) }, null, null)
            ThreadMemoryCache.clear()
        } catch (e: Exception) { }
    }
}

/** Optional: remove one-time codes older than a day, to keep the inbox clean. */
object Cleanup {
    fun run(c: Context) {
        val hours = Prefs.cleanCodesHours(c)
        if (hours <= 0 || !Sms.isDefault(c)) return
        val p = Sahl.prefs(c)
        val interval = if (hours <= 1) 30 * 60_000L else 6 * 3600_000L
        if (System.currentTimeMillis() - p.getLong("last_clean", 0) < interval) return
        p.edit().putLong("last_clean", System.currentTimeMillis()).apply()
        val cutoff = System.currentTimeMillis() - hours * 3600_000L
        val ids = ArrayList<Long>()
        try {
            c.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY),
                "${Telephony.Sms.DATE}<?", arrayOf(cutoff.toString()), null)?.use {
                while (it.moveToNext()) if (Sms.otp(it.getString(1) ?: "") != null) ids.add(it.getLong(0))
            }
            if (ids.isNotEmpty()) {
                for (chunk in ids.chunked(500)) {
                    c.contentResolver.delete(Telephony.Sms.CONTENT_URI, "${Telephony.Sms._ID} IN (${chunk.joinToString(",")})", null)
                }
            }
        } catch (e: Exception) { }
    }
}
