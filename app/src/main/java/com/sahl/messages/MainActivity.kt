package com.sahl.messages

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : SahlActivity() {
    private val main = Handler(Looper.getMainLooper())
    private var all: List<Conversation> = emptyList()
    private var query = ""
    private var unreadOnly = false
    private var cat = -1                       // -1 = all categories
    private lateinit var dates: LinearLayout
    private var dateFilter = 0                 // 0 any · 1 today · 2 yesterday · 3 last 7 days · 4 last 30 days · 5 picked day
    private var pickedDay: java.time.LocalDate? = null
    private var dateThreads: Set<Long>? = null // threads with messages in the chosen period
    private var dateGeneration = 0
    private lateinit var list: ListView
    private lateinit var stickyDayPill: TextView
    private var cardPositions: List<DayCardPosition> = emptyList()
    private lateinit var banner: LinearLayout
    private lateinit var empty: LinearLayout
    private lateinit var emptyIcon: ImageView
    private lateinit var emptyText: TextView
    private lateinit var emptyShowAll: TextView
    private lateinit var searchInput: EditText
    private lateinit var chips: LinearLayout
    private var shown: List<Conversation> = emptyList()
    private val adapter = Adapter()
    private var simLabels: Map<Int, String> = emptyMap()
    private val selected = LinkedHashSet<Long>()
    private val selecting get() = selected.isNotEmpty()
    private lateinit var normalHeader: View
    private lateinit var selectBar: LinearLayout
    private lateinit var selectTitle: TextView
    private lateinit var folderBar: LinearLayout
    private lateinit var folderTitle: TextView
    private lateinit var folderAction: TextView
    private lateinit var chipsScroll: HorizontalScrollView
    private lateinit var datesScroll: HorizontalScrollView
    private lateinit var bankCard: LinearLayout
    private lateinit var fabView: View
    private var folder = 0                       // 0 inbox · 1 archived · 2 spam · 3 locked
    private var bankExpanded = false
    private var lastBankReport: BankReport? = null
    private var hiddenLookups: Set<String> = emptySet()
    private var searchMatches: Map<Long, Pair<Long, String>> = emptyMap()
    private var pendingSearch: Runnable? = null
    private var lastDeepQuery = ""
    private var lastBankKey = ""
    private val prewarmGeneration = java.util.concurrent.atomic.AtomicInteger(0)
    private var prewarmFuture: java.util.concurrent.Future<*>? = null
    private var prewarmPostRunnable: Runnable? = null
    private var lastPrewarmIds: List<Long> = emptyList()
    private var isActivityStarted = false

    private val perms = arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS,
        Manifest.permission.READ_CONTACTS, Manifest.permission.READ_PHONE_STATE)
    private fun granted() = perms.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) { main.removeCallbacks(reload); main.postDelayed(reload, 300) }
    }
    private val reload = Runnable { load() }
    private var observing = false
    private var contactsReceiverRegistered = false
    private val contactsReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            if (intent?.getStringExtra(Sahl.EXTRA_EVENT) == Sahl.EVENT_CONTACTS_CHANGED) {
                Names.clear()
                main.removeCallbacks(reload)
                main.postDelayed(reload, 150)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val frame = FrameLayout(this).apply { setBackgroundColor(col(R.color.bg)) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        frame.addView(root, FrameLayout.LayoutParams(-1, -1))
        normalHeader = header(getString(R.string.app_name), false, listOf(
            R.drawable.ic_calendar to { openCalendarSheet() },
            R.drawable.ic_star to { startActivity(Intent(this, StarredActivity::class.java)) },
            R.drawable.ic_tune to { startActivity(Intent(this, SettingsActivity::class.java)) },
            R.drawable.ic_more to { overflowMenu() }))
        root.addView(normalHeader)
        selectBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(col(R.color.tonal))
            setPadding(px(8), px(10), px(8), px(10))
            visibility = View.GONE
            addView(iconButton(R.drawable.ic_close, 0, col(R.color.text), 44, 22) { clearSelection() })
            selectTitle = text("", 18f, col(R.color.text), true).apply { setPaddingRelative(px(8), 0, 0, 0) }
            addView(selectTitle, LinearLayout.LayoutParams(0, -2, 1f))
            addView(iconButton(R.drawable.ic_check, 0, col(R.color.emerald), 44, 22) { markSelectedRead() })
            addView(iconButton(R.drawable.ic_star, 0, col(R.color.text), 44, 22) { togglePinSelected() })
            addView(iconButton(R.drawable.ic_bell, 0, col(R.color.text), 44, 22) { toggleMuteSelected() })
            addView(iconButton(R.drawable.ic_delete, 0, col(R.color.danger), 44, 22) { deleteSelected() })
            addView(iconButton(R.drawable.ic_more, 0, col(R.color.text), 44, 22) { selectionMenu() })
        }
        root.addView(selectBar)
        folderBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(col(R.color.card))
            setPadding(px(8), px(8), px(12), px(8))
            visibility = View.GONE
            addView(iconButton(R.drawable.ic_back, 0, col(R.color.text), 42, 22) { setFolder(0) })
            folderTitle = text("", 18f, col(R.color.text), true).apply { setPaddingRelative(px(6), 0, 0, 0) }
            addView(folderTitle, LinearLayout.LayoutParams(0, -2, 1f))
            folderAction = text("", 13f, col(R.color.emerald), true).apply {
                background = round(col(R.color.tonal), 14f)
                setPadding(px(12), px(6), px(12), px(6))
                visibility = View.GONE
            }.press(14f)
            addView(folderAction)
        }
        root.addView(folderBar)
        banner = card().apply { background = round(col(R.color.tonal), 22f); elevation = 0f }
        root.addView(banner, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(4), px(16), px(6)) })
        val (search, searchEt) = searchBox(getString(R.string.search)) { query = it; filter() }
        searchInput = searchEt
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(2), px(16), px(6)) })
        chips = LinearLayout(this).apply { setPaddingRelative(px(16), px(2), px(16), px(6)) }
        chipsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }
        root.addView(chipsScroll)
        dates = LinearLayout(this).apply { setPaddingRelative(px(16), 0, px(16), px(6)) }
        datesScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(dates) }
        root.addView(datesScroll)
        bankCard = card().apply {
            background = round(col(R.color.card), 20f, col(R.color.line))
            visibility = View.GONE
        }
        root.addView(bankCard, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(2), px(16), px(6)) })
        val body = FrameLayout(this)
        list = ListView(this).apply {
            divider = null; selector = android.graphics.drawable.ColorDrawable(0); clipToPadding = false; setPadding(0, px(40), 0, px(96))
            adapter = this@MainActivity.adapter
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {
                    if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                        scheduleVisiblePrewarm()
                    }
                }
                override fun onScroll(view: AbsListView?, first: Int, visible: Int, total: Int) {
                    updateStickyDayPill()
                }
            })
        }
        body.addView(list, FrameLayout.LayoutParams(-1, -1))
        stickyDayPill = text("", 12f, col(R.color.emerald), true).apply {
            background = round(col(R.color.day_pill_bg), 16f, col(R.color.day_pill_border))
            setPadding(px(14), px(5), px(14), px(5))
            elevation = 2f * dp
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        body.addView(stickyDayPill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = px(6)
            marginStart = px(16)
            marginEnd = px(16)
        })
        val ar = resources.configuration.locales[0].language == "ar"
        empty = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            setPadding(px(32), px(24), px(32), px(96))
            emptyIcon = ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_chat)
                imageTintList = ColorStateList.valueOf(col(R.color.emerald))
            }
            val badge = FrameLayout(this@MainActivity).apply {
                background = oval(col(R.color.tonal))
                addView(emptyIcon, FrameLayout.LayoutParams(px(30), px(30), Gravity.CENTER))
            }
            addView(badge, LinearLayout.LayoutParams(px(64), px(64)))
            emptyText = text(getString(R.string.no_messages), 15f, col(R.color.sub)).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(14), 0, 0)
            }
            addView(emptyText)
            emptyShowAll = pillButton(if (ar) "عرض الكل" else "Show All", PillStyle.TONAL, compact = true) {
                resetFilters()
            }.apply { visibility = View.GONE }
            addView(emptyShowAll, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(14) })
        }
        body.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        fabView = fab(R.drawable.ic_add) { startActivity(Intent(this, ComposeActivity::class.java)) }
        frame.addView(fabView,
            FrameLayout.LayoutParams(px(58), px(58), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(22), px(26)) })
        setContentView(frame)
        Updater.dailyCheck(this)
        Updater.checkOnStart(this)
        if (!crashOpen && !granted()) askPermissions()
    }

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
    }

    override fun onResume() {
        super.onResume()
        Updater.resumeInstall(this)
        renderBanner(); renderChips(); renderDates()
        if (granted()) {
            val s = Sms.sims(this)
            simLabels = if (s.size > 1) s.associate { it.subId to it.label } else emptyMap()
            if (!observing) {
                contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
                contentResolver.registerContentObserver(Telephony.MmsSms.CONTENT_URI, true, observer)
                observing = true
            }
            if (!contactsReceiverRegistered) {
                val filter = android.content.IntentFilter(Sahl.ACTION_EVENT)
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(contactsReceiver, filter, Sahl.PERMISSION, null, android.content.Context.RECEIVER_EXPORTED)
                } else {
                    registerReceiver(contactsReceiver, filter, Sahl.PERMISSION, null)
                }
                contactsReceiverRegistered = true
            }
            load()
        }
    }

    override fun onStop() {
        super.onStop()
        isActivityStarted = false
        cancelPrewarm()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelPrewarm()
        main.removeCallbacks(reload)
        pendingSearch?.let { main.removeCallbacks(it) }
        if (observing) contentResolver.unregisterContentObserver(observer)
        if (contactsReceiverRegistered) {
            try { unregisterReceiver(contactsReceiver) } catch (_: Exception) { }
            contactsReceiverRegistered = false
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (selecting) clearSelection()
        else if (folder != 0) setFolder(0)
        else super.onBackPressed()
    }

    private fun askPermissions() {
        val p = perms.toMutableList()
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(p.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r); renderBanner(); if (granted()) load()
    }

    @Deprecated("Activity result")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data); renderBanner()
        if (req == 70 && res == RESULT_OK) {
            val uri = data?.data ?: return
            val report = lastBankReport ?: return
            runBg(
                work = {
                    try {
                        contentResolver.openOutputStream(uri)?.use { it.write(BankSummary.toCsv(report).toByteArray(Charsets.UTF_8)) }
                        true
                    } catch (_: Exception) { false }
                },
                onUi = { ok -> if (ok) toast(R.string.csv_exported) else toast(R.string.backup_failed) }
            )
            return
        }
        // Android blocks SMS for apps installed from a file until "restricted settings" are allowed
        if (req == 5 && !Sms.isDefault(this)) restrictedHelp() else if (!granted()) askPermissions()
    }

    private fun restrictedHelp() {
        sahlAlertDialog(
            title = getString(R.string.restricted_title),
            message = getString(R.string.restricted_steps),
            positiveText = getString(R.string.open_app_info),
            negativeText = getString(R.string.cancel),
            onPositive = {
                try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))) } catch (_: Exception) { }
            }
        )
    }

    private fun renderBanner() {
        banner.removeAllViews()
        val msg: Int; val btn: Int; val go: () -> Unit
        when {
            !Sms.isDefault(this) -> { msg = R.string.make_default; btn = R.string.set_default; go = {
                try { startActivityForResult(getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_SMS), 5) } catch (e: Exception) { }
            } }
            !granted() -> { msg = R.string.need_permission; btn = R.string.allow; go = { askPermissions() } }
            else -> { banner.visibility = View.GONE; return }
        }
        banner.visibility = View.VISIBLE
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(icon(R.drawable.ic_chat, col(R.color.emerald), 22))
        row.addView(text(getString(msg), 14f).apply { setPaddingRelative(px(12), 0, px(8), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(text(getString(btn), 14f, 0xFFFFFFFF.toInt(), true).apply {
            background = round(col(R.color.emerald), 20f); setPadding(px(14), px(8), px(14), px(8)); setOnClickListener { go() }
        }.press(20f))
        banner.addView(row)
    }

    private fun renderChips() {
        chips.removeAllViews()
        fun chip(label: String, on: Boolean, go: () -> Unit) = chips.addView(text(label, 13f,
            if (on) 0xFFFFFFFF.toInt() else col(R.color.text), on).apply {
            background = round(if (on) col(R.color.emerald) else col(R.color.tonal), 18f)
            setPadding(px(16), px(8), px(16), px(8)); setOnClickListener { go() }
        }.press(18f), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
        fun count(k: Int) = all.count { it.category == k && it.unread > 0 }.let { if (it > 0) " $it" else "" }
        chip(getString(R.string.all), !unreadOnly && cat == -1) { unreadOnly = false; cat = -1; renderChips(); filter() }
        chip(getString(R.string.unread), unreadOnly) { unreadOnly = true; cat = -1; renderChips(); filter() }
        chip(getString(R.string.cat_personal) + count(Category.PERSONAL), cat == Category.PERSONAL) { cat = Category.PERSONAL; unreadOnly = false; renderChips(); filter() }
        chip(getString(R.string.cat_codes), cat == Category.CODES) { cat = Category.CODES; unreadOnly = false; renderChips(); filter() }
        chip(getString(R.string.cat_banks) + count(Category.BANKS), cat == Category.BANKS) { cat = Category.BANKS; unreadOnly = false; renderChips(); filter() }
        chip(getString(R.string.cat_offers) + count(Category.OFFERS), cat == Category.OFFERS) { cat = Category.OFFERS; unreadOnly = false; renderChips(); filter() }
    }

    /** The last list is saved, so the app shows it instantly next time while it refreshes. */
    private fun saveCache(l: List<Conversation>) = Sms.saveCache(this, l)

    private fun readCache(): List<Conversation> = Sms.readCache(this)

    private fun renderDates() {
        dates.removeAllViews()
        fun dchip(label: String, on: Boolean, go: () -> Unit) = dates.addView(text(label, 12f,
            if (on) col(R.color.emerald) else col(R.color.sub), on).apply {
            background = if (on) round(col(R.color.tonal), 14f) else round(0, 14f, col(R.color.line))
            setPadding(px(12), px(6), px(12), px(6)); setOnClickListener { go() }
        }.press(14f), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6) })
        dchip(getString(R.string.any_time), dateFilter == 0) { setDate(0) }
        dchip(getString(R.string.today), dateFilter == 1) { setDate(1) }
        dchip(getString(R.string.yesterday), dateFilter == 2) { setDate(2) }
        dchip(getString(R.string.last_7), dateFilter == 3) { setDate(3) }
        dchip(getString(R.string.last_30), dateFilter == 4) { setDate(4) }
        dchip(if (dateFilter == 5 && pickedDay != null) pickedDay!!.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", resources.configuration.locales[0]))
              else getString(R.string.pick_date), dateFilter == 5) {
            val d = pickedDay ?: java.time.LocalDate.now()
            android.app.DatePickerDialog(this, { _, y, m, day -> pickedDay = java.time.LocalDate.of(y, m + 1, day); setDate(5) },
                d.year, d.monthValue - 1, d.dayOfMonth).show()
        }
    }

    /** Finds conversations that have any message in the chosen period (not just the latest one). */
    private fun setDate(i: Int) {
        dateFilter = i; renderDates()
        val gen = ++dateGeneration
        if (i == 0) { dateThreads = null; filter(); return }
        val zone = java.time.ZoneId.systemDefault(); val today = java.time.LocalDate.now()
        val (from, to) = when (i) {
            1 -> today to today.plusDays(1)
            2 -> today.minusDays(1) to today
            3 -> today.minusDays(6) to today.plusDays(1)
            4 -> today.minusDays(29) to today.plusDays(1)
            else -> (pickedDay ?: today).let { it to it.plusDays(1) }
        }
        val a = from.atStartOfDay(zone).toInstant().toEpochMilli(); val b = to.atStartOfDay(zone).toInstant().toEpochMilli()
        runBg(
            work = {
                val set = HashSet<Long>()
                try {
                    contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.THREAD_ID), "${Telephony.Sms.DATE}>=? AND ${Telephony.Sms.DATE}<?",
                        arrayOf(a.toString(), b.toString()), null)?.use { while (it.moveToNext()) set.add(it.getLong(0)) }
                    contentResolver.query(Telephony.Mms.CONTENT_URI, arrayOf("thread_id"), "date>=? AND date<?",
                        arrayOf((a / 1000).toString(), (b / 1000).toString()), null)?.use { while (it.moveToNext()) set.add(it.getLong(0)) }
                } catch (_: Exception) { }
                set
            },
            onUi = { set ->
                if (gen == dateGeneration) {
                    dateThreads = set
                    filter()
                }
            }
        )
    }

    private fun load() {
        val cached = readCache()
        if (all.isEmpty() && cached.isNotEmpty()) {
            all = cached
            Names.seed(cached)
            renderChips(); filter()
        }
        runBg(work = {
            hiddenLookups = ChatVault.contactsVaultLookups(this)
            // 1. Fast pass: load latest conversations using already-cached contact names so new messages show immediately
            val fast = try { Sms.conversations(this, lookupContacts = false) } catch (_: Exception) { emptyList() }
            if (fast.isNotEmpty()) postUi { all = fast; renderChips(); filter() }
            // 2. Full pass: resolve any missing contact names in the background
            val c = try { Sms.conversations(this, lookupContacts = true) } catch (_: Exception) { fast }
            Spam.warmGuardCache(this, c.filter { !it.saved && !it.group }.map { it.address })
            postUi { all = c; renderChips(); filter() }
            saveCache(c)
            Cleanup.run(this)
            Scheduled.sendDue(this)
        })
    }

    private fun bucketOf(cv: Conversation): Int = when {
        ChatVault.isLocked(this, cv.threadId, cv.lookup, hiddenLookups) -> 3
        Spam.isSpam(this, cv.threadId, cv.address, cv.snippet) -> 2
        Archive.isArchived(this, cv.threadId) -> 1
        else -> 0
    }

    private fun setFolder(f: Int) {
        if (f == 3 && !ChatVault.unlocked()) {
            ChatVault.unlock(this) { setFolder(3) }
            return
        }
        folder = f
        clearSelection()
        syncSelectionChrome()
        filter()
    }

    private fun resetFilters() {
        unreadOnly = false
        cat = -1
        dateFilter = 0
        pickedDay = null
        dateThreads = null
        if (query.isNotEmpty()) {
            query = ""
            searchInput.setText("")
        }
        renderChips()
        renderDates()
        filter()
    }

    private fun updateEmptyState() {
        val showEmpty = shown.isEmpty() && granted()
        empty.visibility = if (showEmpty) View.VISIBLE else View.GONE
        if (!showEmpty) return
        val ar = resources.configuration.locales[0].language == "ar"
        val hasInboxFilter = folder == 0 && (unreadOnly || cat != -1 || dateFilter != 0)
        val hasSearch = query.isNotBlank()
        val (ic, msg) = when {
            hasSearch -> R.drawable.ic_search to if (ar) "لا توجد نتائج مطابقة" else "No matching messages"
            folder == 1 -> R.drawable.ic_history to if (ar) "لا توجد محادثات مؤرشفة" else "No archived conversations"
            folder == 2 -> R.drawable.ic_block to if (ar) "لا توجد رسائل مزعجة أو محظورة" else "No spam or blocked messages"
            folder == 3 -> R.drawable.ic_lock to if (ar) "لا توجد محادثات مقفلة" else "No locked chats"
            unreadOnly -> R.drawable.ic_check to getString(R.string.no_unread)
            cat == Category.CODES -> R.drawable.ic_chat to if (ar) "لا توجد رموز تحقق" else "No verification codes"
            cat == Category.BANKS -> R.drawable.ic_work to if (ar) "لا توجد رسائل بنكية" else "No bank messages"
            cat == Category.OFFERS -> R.drawable.ic_label to if (ar) "لا توجد عروض" else "No offers"
            cat == Category.PERSONAL || dateFilter != 0 -> R.drawable.ic_chat to if (ar) "لا توجد رسائل تطابق الفلتر" else "No messages match this filter"
            else -> R.drawable.ic_chat to getString(R.string.no_messages)
        }
        emptyIcon.setImageResource(ic)
        emptyText.text = msg
        emptyShowAll.visibility = if (hasSearch || hasInboxFilter) View.VISIBLE else View.GONE
    }

    private fun filter() {
        val words = Norm.text(query).split(' ').filter { it.isNotBlank() }
        val dq = Norm.digits(query)
        val inFolder = all.filter { bucketOf(it) == folder }
        shown = inFolder.filter { cv ->
            (folder != 0 || ((!unreadOnly || cv.unread > 0) && (cat == -1 || cv.category == cat) && (dateThreads?.contains(cv.threadId) ?: true))) &&
                (words.isEmpty() || words.all { w ->
                    Norm.text(cv.name ?: "").contains(w) || Norm.text(cv.snippet).contains(w)
                } || (dq.length >= 3 && Norm.digits(cv.address).contains(dq)))
        }
        // Search inside every message asynchronously (debounced) so typing never blocks the UI thread
        if (words.isNotEmpty() && query.length >= 2) {
            val q = query
            if (q == lastDeepQuery && searchMatches.isNotEmpty()) {
                val extraIds = searchMatches.keys.filter { t -> shown.none { it.threadId == t } }.toSet()
                if (extraIds.isNotEmpty()) shown = shown + inFolder.filter { it.threadId in extraIds }
            } else {
                pendingSearch?.let { main.removeCallbacks(it) }
                val r = Runnable {
                    runBg(
                        work = { deepSearch(q) },
                        onUi = { matches ->
                            if (query == q) {
                                lastDeepQuery = q
                                searchMatches = matches
                                filter()
                            }
                        }
                    )
                }
                pendingSearch = r
                main.postDelayed(r, 180)
            }
        } else {
            pendingSearch?.let { main.removeCallbacks(it) }
            pendingSearch = null
            lastDeepQuery = ""
            searchMatches = emptyMap()
        }
        val validIds = all.map { it.threadId }.toSet()
        selected.retainAll(validIds)
        val pinnedCount = shown.count { it.pinned }
        cardPositions = if (pinnedCount == 0) {
            DayGrouping.computeCardPositions(shown) { it.date }
        } else {
            val pinnedPart = shown.take(pinnedCount).mapIndexed { idx, cv ->
                DayCardPosition(SahlDates.dayOf(cv.date), isFirstInGroup = idx == 0, isLastInGroup = idx == pinnedCount - 1)
            }
            val unpinnedPart = DayGrouping.computeCardPositions(shown.drop(pinnedCount)) { it.date }
            pinnedPart + unpinnedPart
        }
        syncSelectionChrome()
        refreshBankSummary()
        adapter.notifyDataSetChanged()
        list.post { updateStickyDayPill() }
        updateEmptyState()
        schedulePrewarm(shown)
    }

    private fun cancelPrewarm() {
        prewarmGeneration.incrementAndGet()
        prewarmPostRunnable?.let {
            if (::list.isInitialized) list.removeCallbacks(it)
            main.removeCallbacks(it)
        }
        prewarmPostRunnable = null
        prewarmFuture?.cancel(true)
        prewarmFuture = null
        lastPrewarmIds = emptyList()
    }

    private fun scheduleVisiblePrewarm() {
        if (!isActivityStarted || isFinishing || isDestroyed || shown.isEmpty() || !::list.isInitialized) return
        val first = (list.firstVisiblePosition - 2).coerceAtLeast(0)
        val last = (list.lastVisiblePosition + 6).coerceAtMost(shown.lastIndex)
        if (first > last) return
        val ids = ArrayList<Long>(last - first + 1)
        for (i in first..last) {
            val tid = shown[i].threadId
            if (tid > 0L) ids.add(tid)
        }
        submitPrewarmIds(ids, maxThreads = 16)
    }

    private fun schedulePrewarm(conversations: List<Conversation>) {
        if (!isActivityStarted || isFinishing || isDestroyed || query.isNotBlank() || conversations.isEmpty()) {
            return
        }
        val topThreadIds = conversations.asSequence()
            .map { it.threadId }
            .filter { it > 0L }
            .distinct()
            .take(20)
            .toList()
        submitPrewarmIds(topThreadIds, maxThreads = 20)
    }

    private fun submitPrewarmIds(candidateIds: List<Long>, maxThreads: Int) {
        if (candidateIds.isEmpty()) return
        val pending = ThreadPrewarmer.selectThreadsToWarm(candidateIds, ThreadMemoryCache.cache(), maxThreads)
        if (pending.isEmpty()) return
        if (prewarmFuture?.isDone == false && pending == lastPrewarmIds) return
        cancelPrewarm()
        lastPrewarmIds = pending

        val gen = prewarmGeneration.get()
        val postRunnable = Runnable {
            prewarmPostRunnable = null
            if (gen != prewarmGeneration.get() || !isActivityStarted || isFinishing || isDestroyed) return@Runnable
            val targets = ThreadPrewarmer.selectThreadsToWarm(pending, ThreadMemoryCache.cache(), maxThreads)
            if (targets.isEmpty()) return@Runnable
            val app = applicationContext
            prewarmFuture = ThreadPrewarmer.executor.submit {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE)
                } catch (_: Throwable) { }
                ThreadPrewarmer.warmThreads(
                    threadIds = targets,
                    cache = ThreadMemoryCache.cache(),
                    isCancelled = {
                        gen != prewarmGeneration.get() || !isActivityStarted || isFinishing || isDestroyed || Thread.currentThread().isInterrupted
                    },
                    maxThreads = maxThreads,
                    messagesPerThread = ThreadPrewarmer.DEFAULT_MESSAGES_PER_THREAD
                ) { tid, limit ->
                    val page = Sms.messagesPage(app, tid, limit)
                    if (page.items.isEmpty()) null else CachedThread(page.items, page.hasMore)
                }
            }
        }
        prewarmPostRunnable = postRunnable
        list.post(postRunnable)
    }

    private fun deepSearch(q: String): Map<Long, Pair<Long, String>> = try {
        val out = LinkedHashMap<Long, Pair<Long, String>>()
        contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.BODY),
            "${Telephony.Sms.BODY} LIKE ?",
            arrayOf("%$q%"),
            "${Telephony.Sms.DATE} DESC"
        )?.use {
            while (it.moveToNext() && out.size < 60) {
                val tid = it.getLong(1)
                if (tid !in out) out[tid] = it.getLong(0) to (it.getString(2) ?: "")
            }
        }
        out
    } catch (_: Exception) { emptyMap() }

    private fun refreshBankSummary() {
        if (folder != 0 || cat != Category.BANKS || !granted()) {
            bankCard.visibility = View.GONE
            return
        }
        val bankConvs = all.filter { bucketOf(it) == 0 && it.category == Category.BANKS }
        if (bankConvs.isEmpty()) {
            bankCard.visibility = View.GONE
            return
        }
        val key = bankConvs.joinToString(",") { "${it.threadId}:${it.date}" }
        if (key == lastBankKey && lastBankReport != null) {
            renderBankCard(lastBankReport!!)
            return
        }
        runBg(
            work = { BankSummary.analyze(this, bankConvs) },
            onUi = { report ->
                lastBankKey = key
                if (folder == 0 && cat == Category.BANKS) renderBankCard(report)
            }
        )
    }

    private fun renderBankCard(report: BankReport) {
        lastBankReport = report
        bankCard.removeAllViews()
        bankCard.visibility = View.VISIBLE
        val headerRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { bankExpanded = !bankExpanded; renderBankCard(report) }
        }
        headerRow.addView(icon(R.drawable.ic_work, col(R.color.emerald), 20))
        val spendStr = report.monthSpend.entries.joinToString(" · ") { BankSummary.formatMoney(it.key, it.value) }
            .ifEmpty { getString(R.string.no_bank_tx) }
        val hdrText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPaddingRelative(px(10), 0, px(8), 0) }
        hdrText.addView(text(getString(R.string.bank_summary), 14f, col(R.color.emerald), true))
        hdrText.addView(text("${getString(R.string.this_month_spend)}: $spendStr", 13f, col(R.color.text), true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        headerRow.addView(hdrText, LinearLayout.LayoutParams(0, -2, 1f))
        headerRow.addView(text(if (bankExpanded) "▲" else "▼", 13f, col(R.color.sub), true).apply { setPadding(px(6), 0, px(2), 0) })
        bankCard.addView(headerRow)

        if (!bankExpanded) return

        if (report.monthCredit.isNotEmpty()) {
            val credStr = report.monthCredit.entries.joinToString(" · ") { BankSummary.formatMoney(it.key, it.value) }
            bankCard.addView(text("${getString(R.string.this_month_credit)}: $credStr", 12.5f, col(R.color.ok), true).apply {
                setPadding(0, px(8), 0, 0)
            })
        }
        if (report.balances.isNotEmpty()) {
            bankCard.addView(text(getString(R.string.latest_balances), 12f, col(R.color.sub), true).apply { setPadding(0, px(8), 0, px(2)) })
            for (b in report.balances.take(4)) {
                val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(2), 0, px(2)) }
                r.addView(text(b.bank, 13f, col(R.color.text)).apply { maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(text(BankSummary.formatMoney(b.currency, b.balance), 13f, col(R.color.emerald), true))
                bankCard.addView(r)
            }
        }
        if (report.recent.isNotEmpty()) {
            bankCard.addView(text(getString(R.string.recent_transactions), 12f, col(R.color.sub), true).apply { setPadding(0, px(8), 0, px(2)) })
            for (tx in report.recent.take(5)) {
                val r = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(4), 0, px(4))
                    setOnClickListener {
                        all.firstOrNull { it.threadId == tx.threadId }?.let { open(it) }
                    }
                }.press(10f)
                r.addView(text(tx.merchant, 13f, col(R.color.text)).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(0, -2, 1f))
                val sign = if (tx.isDebit) "-" else "+"
                r.addView(text("$sign${BankSummary.formatMoney(tx.currency, tx.amount)}", 13f,
                    col(if (tx.isDebit) R.color.danger else R.color.ok), true))
                bankCard.addView(r)
            }
            bankCard.addView(text(getString(R.string.export_csv), 13f, 0xFFFFFFFF.toInt(), true).apply {
                gravity = Gravity.CENTER
                background = round(col(R.color.emerald), 14f)
                setPadding(px(14), px(8), px(14), px(8))
                setOnClickListener {
                    try {
                        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("text/csv")
                            .putExtra(Intent.EXTRA_TITLE, "SahlBankSummary-" + java.time.LocalDate.now() + ".csv"), 70)
                    } catch (_: Exception) { }
                }
            }.press(14f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        }
    }

    private fun markReadLocally(threadId: Long) = markReadLocally(setOf(threadId))

    private fun markReadLocally(threadIds: Set<Long>) {
        var changed = false
        all = all.map { if (it.threadId in threadIds && it.unread > 0) { changed = true; it.copy(unread = 0) } else it }
        if (changed) {
            renderChips(); filter()
            val snap = all
            runBg(work = { saveCache(snap) })
        }
    }

    private fun open(cv: Conversation) {
        ThreadUrgentLoader.prefetchSms(applicationContext, cv.threadId)
        val i = Intent(this, ThreadActivity::class.java).putExtra("thread", cv.threadId)
            .putExtra("address", if (cv.group) cv.members.joinToString(",") else cv.address)
            .putExtra("cached_name", cv.name)
            .putExtra("cached_saved", cv.saved)
        searchMatches[cv.threadId]?.let { (msgId, _) ->
            i.putExtra("highlight_msg_id", msgId)
            if (query.isNotBlank()) i.putExtra("search_query", query)
        }
        startActivity(i)
        if (cv.unread > 0 && Sms.isDefault(this)) markReadLocally(cv.threadId)
    }

    private fun syncSelectionChrome() {
        val on = selecting
        normalHeader.visibility = if (on || folder != 0) View.GONE else View.VISIBLE
        selectBar.visibility = if (on) View.VISIBLE else View.GONE
        folderBar.visibility = if (!on && folder != 0) View.VISIBLE else View.GONE
        chipsScroll.visibility = if (folder == 0) View.VISIBLE else View.GONE
        datesScroll.visibility = if (folder == 0) View.VISIBLE else View.GONE
        fabView.visibility = if (on || folder != 0) View.GONE else View.VISIBLE
        if (on) selectTitle.text = getString(R.string.selected_count, selected.size)
        if (!on && folder != 0) {
            folderTitle.text = when (folder) {
                1 -> getString(R.string.archived)
                2 -> getString(R.string.spam_blocked)
                else -> getString(R.string.locked_chats)
            }
            when (folder) {
                2 -> {
                    folderAction.visibility = View.VISIBLE
                    folderAction.text = getString(R.string.rules)
                    folderAction.setOnClickListener { startActivity(Intent(this, SpamRulesActivity::class.java)) }
                }
                3 -> {
                    folderAction.visibility = View.VISIBLE
                    folderAction.text = getString(R.string.lock_now)
                    folderAction.setOnClickListener { ChatVault.lock(); setFolder(0) }
                }
                else -> folderAction.visibility = View.GONE
            }
        }
    }

    private fun updateSelectionUi() {
        syncSelectionChrome()
        adapter.notifyDataSetChanged()
    }

    private fun toggleSelect(threadId: Long) {
        if (!selected.add(threadId)) selected.remove(threadId)
        updateSelectionUi()
    }

    private fun clearSelection() {
        selected.clear()
        updateSelectionUi()
    }

    private fun selectAllShown() {
        selected.addAll(shown.map { it.threadId })
        updateSelectionUi()
    }

    private fun selectedConversations(): List<Conversation> = all.filter { it.threadId in selected }

    private fun overflowMenu() {
        var archCount = 0; var spamCount = 0; var lockCount = 0
        for (cv in all) when (bucketOf(cv)) {
            1 -> archCount++
            2 -> spamCount++
            3 -> lockCount++
        }
        val schedCount = Scheduled.all(this).size
        val items = mutableListOf(
            Triple(R.drawable.ic_check, getString(R.string.mark_all_read)) { markAllRead() }
        )
        if (shown.isNotEmpty()) {
            items.add(Triple(R.drawable.ic_chat, getString(R.string.select_all)) { selectAllShown() })
        }
        items.add(Triple(R.drawable.ic_history, getString(R.string.archived) + if (archCount > 0) " ($archCount)" else "") { setFolder(1) })
        items.add(Triple(R.drawable.ic_block, getString(R.string.spam_blocked) + if (spamCount > 0) " ($spamCount)" else "") { setFolder(2) })
        items.add(Triple(R.drawable.ic_lock, getString(R.string.locked_chats) + if (lockCount > 0) " ($lockCount)" else "") { setFolder(3) })
        items.add(Triple(R.drawable.ic_history, getString(R.string.scheduled_messages) + if (schedCount > 0) " ($schedCount)" else "") {
            startActivity(Intent(this, ScheduledActivity::class.java))
        })
        sheet(null, items)
    }

    private fun markAllRead() {
        if (!Sms.isDefault(this)) { toast(R.string.make_default); return }
        if (all.none { it.unread > 0 }) { toast(R.string.no_unread); return }
        all = all.map { if (it.unread > 0) it.copy(unread = 0) else it }
        renderChips(); filter(); saveCache(all)
        toast(R.string.all_marked_read)
        runBg(work = { Sms.markAllRead(this) })
    }

    private fun markSelectedRead() {
        if (!Sms.isDefault(this)) { toast(R.string.make_default); return }
        val ids = selected.toSet()
        clearSelection()
        markReadLocally(ids)
        toast(R.string.marked_read)
        runBg(work = { for (id in ids) Sms.markRead(this, id) })
    }

    private fun markSelectedUnread() {
        if (!Sms.isDefault(this)) { toast(R.string.make_default); return }
        val ids = selected.toSet()
        clearSelection()
        var changed = false
        all = all.map { if (it.threadId in ids && it.unread == 0) { changed = true; it.copy(unread = 1) } else it }
        if (changed) { renderChips(); filter(); saveCache(all) }
        runBg(work = { for (id in ids) Sms.markUnread(this, id) })
    }

    private fun togglePinSelected() {
        val cvs = selectedConversations()
        val pin = cvs.any { !it.pinned }
        val ids = selected.toSet()
        Prefs.setPinned(this, ids, pin)
        clearSelection()
        load()
    }

    private fun toggleMuteSelected() {
        val cvs = selectedConversations()
        val mute = cvs.any { !it.muted }
        val ids = selected.toSet()
        Prefs.setMuted(this, ids, mute)
        clearSelection()
        load()
    }

    private fun toggleHiddenSelected() {
        val ids = selected.toSet()
        val hide = ids.any { !Prefs.hiddenChat(this, it) }
        Prefs.setHiddenChat(this, ids, hide)
        toast(if (hide) R.string.previews_hidden else R.string.previews_shown)
        clearSelection()
    }

    private fun archiveSelected(on: Boolean) {
        val ids = selected.toSet()
        Archive.setArchived(this, ids, on)
        toast(if (on) R.string.archived_toast else R.string.unarchived_toast)
        clearSelection()
        filter()
    }

    private fun blockSelected(block: Boolean) {
        val cvs = selectedConversations()
        for (cv in cvs) {
            if (block) Spam.block(this, cv.threadId, cv.address)
            else Spam.unblock(this, cv.threadId, cv.address)
        }
        toast(if (block) R.string.blocked_moved_spam else R.string.unblocked_toast)
        clearSelection()
        filter()
    }

    private fun lockSelected(lock: Boolean) {
        val ids = selected.toSet()
        ChatVault.setLocked(this, ids, lock)
        toast(if (lock) R.string.locked_toast else R.string.unlocked_toast)
        clearSelection()
        filter()
    }

    private fun deleteSelected() {
        val ids = selected.toSet()
        val msg = if (ids.size == 1) getString(R.string.delete_chat_q) else getString(R.string.delete_chats_q, ids.size)
        sahlAlertDialog(
            title = getString(R.string.delete_chat),
            message = msg,
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            dangerPositive = true,
            onPositive = {
                clearSelection()
                all = all.filter { it.threadId !in ids }
                renderChips(); filter(); saveCache(all)
                runBg(
                    work = { for (id in ids) Sms.deleteThread(this, id) },
                    onUi = { load() }
                )
            }
        )
    }

    private fun selectionMenu() {
        val cvs = selectedConversations()
        val allShownSelected = shown.isNotEmpty() && shown.all { it.threadId in selected }
        val items = mutableListOf<Triple<Int, String, () -> Unit>>(
            Triple(R.drawable.ic_chat, getString(if (allShownSelected) R.string.deselect_all else R.string.select_all)) {
                if (allShownSelected) clearSelection() else selectAllShown()
            },
            Triple(R.drawable.ic_check, getString(R.string.mark_read)) { markSelectedRead() },
            Triple(R.drawable.ic_mail, getString(R.string.mark_unread)) { markSelectedUnread() },
            Triple(R.drawable.ic_star, getString(if (cvs.any { !it.pinned }) R.string.pin else R.string.unpin)) { togglePinSelected() },
            Triple(R.drawable.ic_bell, getString(if (cvs.any { !it.muted }) R.string.mute else R.string.unmute)) { toggleMuteSelected() },
            Triple(R.drawable.ic_visibility_off, getString(if (selected.any { !Prefs.hiddenChat(this, it) }) R.string.hide_previews else R.string.show_previews)) { toggleHiddenSelected() }
        )
        items.add(Triple(R.drawable.ic_history, getString(if (folder == 1) R.string.unarchive else R.string.archive)) {
            archiveSelected(folder != 1)
        })
        items.add(Triple(R.drawable.ic_block, getString(if (folder == 2) R.string.unblock else R.string.block_spam)) {
            blockSelected(folder != 2)
        })
        items.add(Triple(R.drawable.ic_lock, getString(if (folder == 3) R.string.unlock_chat else R.string.lock_chat)) {
            lockSelected(folder != 3)
        })
        if (cvs.size == 1) {
            items.add(Triple(R.drawable.ic_call, getString(R.string.call)) { Sahl.callVia(this, cvs[0].address); clearSelection() })
        }
        items.add(Triple(R.drawable.ic_delete, getString(R.string.delete_chat)) { deleteSelected() })
        sheet(getString(R.string.selected_count, selected.size), items)
    }

    private fun highlightSearch(text: String): CharSequence {
        val q = query.trim()
        if (q.length < 2) return text
        val ranges = Norm.findNormalizedRanges(text, q)
        if (ranges.isEmpty()) return text
        val sp = SpannableString(text)
        val bg = col(R.color.gold)
        val fg = 0xFF1B2A26.toInt()
        for (r in ranges) {
            sp.setSpan(BackgroundColorSpan(bg), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(ForegroundColorSpan(fg), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    private fun stamp(t: Long): String {
        val z = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())
        val d = z.toLocalDate(); val today = LocalDate.now(); val loc = resources.configuration.locales[0]
        return when {
            d == today -> z.format(DateTimeFormatter.ofPattern("HH:mm", loc))
            d == today.minusDays(1) -> getString(R.string.yesterday)
            d.isAfter(today.minusDays(7)) -> z.format(DateTimeFormatter.ofPattern("EEE", loc))
            else -> z.format(DateTimeFormatter.ofPattern("d MMM", loc))
        }
    }

    private fun formatInboxDayPill(day: LocalDate): String =
        SahlDates.formatDayPillLabel(
            date = day,
            today = LocalDate.now(),
            todayLabel = getString(R.string.today),
            yesterdayLabel = getString(R.string.yesterday),
            locale = resources.configuration.locales[0]
        )

    private fun updateStickyDayPill() {
        if (!::list.isInitialized || !::stickyDayPill.isInitialized) return
        if (shown.isEmpty() || cardPositions.size != shown.size) {
            stickyDayPill.visibility = View.GONE
            return
        }
        val threshold = px(40)
        var topPos = list.firstVisiblePosition.coerceIn(0, shown.lastIndex)
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i) ?: continue
            val pos = list.firstVisiblePosition + i
            if (pos in shown.indices && child.bottom > threshold) {
                topPos = pos
                break
            }
        }
        val topConv = shown[topPos]
        val activeDay = cardPositions[topPos].day
        stickyDayPill.text = if (topConv.pinned) getString(R.string.pinned) else formatInboxDayPill(activeDay)
        stickyDayPill.visibility = View.VISIBLE

        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i) ?: continue
            val holder = child.tag as? RowHolder ?: continue
            val pos = list.firstVisiblePosition + i
            if (pos in cardPositions.indices && cardPositions[pos].isFirstInGroup && pos > 0) {
                val overlapsSticky = child.top < px(44) && !shown[pos].pinned && cardPositions[pos].day == activeDay
                holder.dayHeaderPill.alpha = if (overlapsSticky) 0f else 1f
            }
        }
    }

    private fun jumpToDay(targetDay: LocalDate) {
        if (folder != 0) setFolder(0)
        var pos = InboxCalendarIndex.findFirstPositionForDay(shown, targetDay)
        if (pos < 0 && (dateFilter != 0 || unreadOnly || cat != -1 || query.isNotBlank())) {
            resetFilters()
            pos = InboxCalendarIndex.findFirstPositionForDay(shown, targetDay)
        }
        if (pos >= 0) {
            val targetPos = pos
            list.post {
                list.setSelectionFromTop(targetPos, px(40))
                updateStickyDayPill()
            }
        } else {
            toast(R.string.calendar_no_chats)
        }
    }

    private fun openCalendarSheet() {
        val loc = resources.configuration.locales[0]
        val today = LocalDate.now()
        var month = YearMonth.from(pickedDay ?: today)
        var selectedDay = pickedDay ?: today
        var dayCounts = InboxCalendarIndex.buildDayCounts(all)

        val d = android.app.Dialog(this)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val r = 26f * dp
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(col(R.color.card))
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(px(16), px(10), px(16), px(20))
        }
        box.addView(View(this).apply { background = round(col(R.color.line), 3f) },
            LinearLayout.LayoutParams(px(36), px(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(12) })

        val topBar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        topBar.addView(text(getString(R.string.calendar_title), 18f, col(R.color.text), true), LinearLayout.LayoutParams(0, -2, 1f))
        if (dateFilter != 0) {
            topBar.addView(pillButton(getString(R.string.calendar_reset), PillStyle.OUTLINED, compact = true) {
                resetFilters()
                d.dismiss()
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6) })
        }
        val todayBtn = pillButton(getString(R.string.today), PillStyle.TONAL, compact = true) { }
        topBar.addView(todayBtn)
        box.addView(topBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) })

        val navBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = round(col(R.color.day_card), 18f, col(R.color.line))
            setPadding(px(8), px(8), px(8), px(8))
        }
        val prevBtn = text("‹", 22f, col(R.color.emerald), true).apply {
            gravity = Gravity.CENTER
            setPadding(px(12), px(4), px(12), px(4))
        }.press(14f)
        val nextBtn = text("›", 22f, col(R.color.emerald), true).apply {
            gravity = Gravity.CENTER
            setPadding(px(12), px(4), px(12), px(4))
        }.press(14f)
        val monthTitles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val gregMonthTv = text("", 15f, col(R.color.text), true).apply { gravity = Gravity.CENTER }
        val hijriMonthTv = text("", 12f, col(R.color.emerald), true).apply { gravity = Gravity.CENTER }
        monthTitles.addView(gregMonthTv)
        monthTitles.addView(hijriMonthTv)
        navBar.addView(prevBtn)
        navBar.addView(monthTitles, LinearLayout.LayoutParams(0, -2, 1f))
        navBar.addView(nextBtn)
        box.addView(navBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })

        val weekRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val baseSunday = LocalDate.of(2026, 12, 13) // Sunday
        val dowFmt = DateTimeFormatter.ofPattern("EEEEE", loc)
        for (i in 0 until 7) {
            val label = baseSunday.plusDays(i.toLong()).format(dowFmt)
            weekRow.addView(text(label, 12f, col(R.color.sub), true).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(4), 0, px(6))
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        box.addView(weekRow)

        val gridContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(gridContainer)

        val selectedBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(col(R.color.tonal), 16f, col(R.color.line))
            setPadding(px(14), px(10), px(14), px(10))
        }
        val selectedDateTv = text("", 13.5f, col(R.color.text), true)
        val selectedCountTv = text("", 12f, col(R.color.sub))
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(10), 0, 0)
        }
        val jumpBtn = pillButton(getString(R.string.calendar_jump), PillStyle.TONAL, compact = true) {
            d.dismiss()
            jumpToDay(selectedDay)
        }
        val filterBtn = pillButton(getString(R.string.calendar_filter), PillStyle.PRIMARY, compact = true) {
            if (folder != 0) setFolder(0)
            pickedDay = selectedDay
            setDate(5)
            d.dismiss()
        }
        actionsRow.addView(jumpBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
        actionsRow.addView(filterBtn)
        selectedBox.addView(selectedDateTv)
        selectedBox.addView(selectedCountTv)
        selectedBox.addView(actionsRow)
        box.addView(selectedBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })

        val monthFmt = DateTimeFormatter.ofPattern("MMMM yyyy", loc)
        lateinit var renderCalendar: () -> Unit

        fun updateSelectedInfo() {
            selectedDateTv.text = formatInboxDayPill(selectedDay)
            val cnt = dayCounts[selectedDay] ?: 0
            selectedCountTv.text = if (cnt > 0) {
                resources.getQuantityString(R.plurals.calendar_day_chats, cnt, cnt)
            } else {
                getString(R.string.calendar_no_chats)
            }
            val inCurrent = InboxCalendarIndex.findFirstPositionForDay(all.filter { bucketOf(it) == folder }, selectedDay) >= 0
            jumpBtn.visibility = if (inCurrent) View.VISIBLE else View.GONE
        }

        renderCalendar = {
            gregMonthTv.text = month.atDay(1).format(monthFmt)
            hijriMonthTv.text = SahlDates.formatHijriMonthRange(month, loc)
            gridContainer.removeAllViews()

            val firstOfMonth = month.atDay(1)
            val leadingEmpty = firstOfMonth.dayOfWeek.value % 7 // Sun=0..Sat=6
            val daysInMonth = month.lengthOfMonth()
            var dayNum = 1
            for (week in 0 until 6) {
                if (dayNum > daysInMonth) break
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for (colIdx in 0 until 7) {
                    val cellIdx = week * 7 + colIdx
                    if (cellIdx < leadingEmpty || dayNum > daysInMonth) {
                        row.addView(View(this), LinearLayout.LayoutParams(0, px(44), 1f))
                    } else {
                        val cellDate = month.atDay(dayNum)
                        dayNum++
                        val isSel = cellDate == selectedDay
                        val isToday = cellDate == today
                        val hasMessages = (dayCounts[cellDate] ?: 0) > 0

                        val cell = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER
                            setPadding(0, px(3), 0, px(3))
                            setOnClickListener {
                                selectedDay = cellDate
                                renderCalendar()
                            }
                        }.press(14f)
                        val numTv = text(
                            if (loc.language == "ar") SahlDates.toArabicDigits(cellDate.dayOfMonth.toString())
                            else cellDate.dayOfMonth.toString(),
                            13.5f,
                            when {
                                isSel -> 0xFFFFFFFF.toInt()
                                isToday -> col(R.color.emerald)
                                else -> col(R.color.text)
                            },
                            isSel || isToday
                        ).apply {
                            gravity = Gravity.CENTER
                            background = when {
                                isSel -> oval(col(R.color.emerald))
                                isToday -> round(col(R.color.tonal), 14f, col(R.color.emerald))
                                else -> null
                            }
                        }
                        cell.addView(numTv, LinearLayout.LayoutParams(px(28), px(28)))
                        val dot = View(this).apply {
                            background = oval(if (isSel) col(R.color.gold) else col(R.color.emerald))
                            visibility = if (hasMessages) View.VISIBLE else View.INVISIBLE
                        }
                        cell.addView(dot, LinearLayout.LayoutParams(px(5), px(5)).apply { topMargin = px(2) })
                        row.addView(cell, LinearLayout.LayoutParams(0, px(44), 1f))
                    }
                }
                gridContainer.addView(row)
            }
            updateSelectedInfo()
        }

        prevBtn.setOnClickListener { month = month.minusMonths(1); renderCalendar() }
        nextBtn.setOnClickListener { month = month.plusMonths(1); renderCalendar() }
        todayBtn.setOnClickListener {
            selectedDay = today
            month = YearMonth.from(today)
            renderCalendar()
        }

        renderCalendar()

        d.setContentView(box)
        applySheetInsets(box)
        d.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            attributes = attributes.apply { windowAnimations = android.R.style.Animation_InputMethod }
            if (Build.VERSION.SDK_INT in 30..34) {
                @Suppress("DEPRECATION")
                setDecorFitsSystemWindows(false)
            }
        }
        d.show()
        box.requestApplyInsets()

        if (granted()) {
            val snapshot = all
            runBg(
                work = {
                    val zone = ZoneId.systemDefault()
                    val extra = HashMap<LocalDate, MutableSet<Long>>()
                    try {
                        contentResolver.query(
                            Telephony.Sms.CONTENT_URI,
                            arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.DATE),
                            null, null, null
                        )?.use { c ->
                            while (c.moveToNext()) {
                                val tid = c.getLong(0)
                                val dt = c.getLong(1)
                                extra.getOrPut(SahlDates.dayOf(dt, zone)) { HashSet() }.add(tid)
                            }
                        }
                        contentResolver.query(
                            Telephony.Mms.CONTENT_URI,
                            arrayOf("thread_id", "date"),
                            null, null, null
                        )?.use { c ->
                            while (c.moveToNext()) {
                                val tid = c.getLong(0)
                                val dt = c.getLong(1) * 1000L
                                extra.getOrPut(SahlDates.dayOf(dt, zone)) { HashSet() }.add(tid)
                            }
                        }
                    } catch (_: Exception) { }
                    InboxCalendarIndex.buildDayCounts(snapshot, extra, zone)
                },
                onUi = { updated ->
                    if (d.isShowing) {
                        dayCounts = updated
                        renderCalendar()
                    }
                }
            )
        }
    }

    private class RowHolder(
        val outer: LinearLayout,
        val dayHeaderSlot: FrameLayout,
        val dayHeaderPill: TextView,
        val cardBg: GradientDrawable,
        val divider: View,
        val bottomSpacer: View,
        val swipe: SwipeRow,
        val row: LinearLayout,
        val avatarBg: GradientDrawable,
        val avatarPhoto: ImageView,
        val avatarLetter: TextView,
        val avatarIcon: ImageView,
        val titleView: TextView,
        val notInContactsView: TextView,
        val pinIcon: ImageView,
        val muteIcon: ImageView,
        val simBadge: TextView,
        val timeView: TextView,
        val otpBadge: TextView,
        val snippetView: TextView,
        val unreadBadge: TextView
    ) {
        var bound: Conversation? = null
        var boundOtp: String? = null
    }

    private inner class Adapter : BaseAdapter() {
        private val tfNormal by lazy { Typeface.create(font, Typeface.NORMAL) }
        private val tfBold by lazy { Typeface.create(font, Typeface.BOLD) }
        private val colDayCard by lazy { col(R.color.day_card) }
        private val colDayPillBg by lazy { col(R.color.day_pill_bg) }
        private val colDayPillBorder by lazy { col(R.color.day_pill_border) }
        private val colLine by lazy { col(R.color.line) }
        private val colTonal by lazy { col(R.color.tonal) }
        private val colEmerald by lazy { col(R.color.emerald) }
        private val colText by lazy { col(R.color.text) }
        private val colSub by lazy { col(R.color.sub) }
        private val colGold by lazy { col(R.color.gold) }
        private val colDanger by lazy { col(R.color.danger) }
        private val colOk by lazy { col(R.color.ok) }
        private val tintWhite = ColorStateList.valueOf(0xFFFFFFFF.toInt())
        private val tintAvatarFallback = ColorStateList.valueOf(0xCCFFFFFF.toInt())

        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = shown[p].threadId
        override fun hasStableIds() = true

        private fun createHolder(): RowHolder {
            var holderRef: RowHolder? = null
            val outer = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
            }

            val dayHeaderPill = text("", 12f, colEmerald, true).apply {
                background = round(colDayPillBg, 16f, colDayPillBorder)
                setPadding(px(14), px(5), px(14), px(5))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val dayHeaderSlot = FrameLayout(this@MainActivity).apply {
                setPadding(px(16), px(8), px(16), px(6))
                visibility = View.GONE
                addView(dayHeaderPill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL))
            }
            outer.addView(dayHeaderSlot, LinearLayout.LayoutParams(-1, -2))

            val row = LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(px(14), px(11), px(14), px(11))
                setBackgroundColor(colDayCard)
                setOnClickListener {
                    val c = holderRef?.bound ?: return@setOnClickListener
                    if (selecting) toggleSelect(c.threadId) else open(c)
                }
                setOnLongClickListener {
                    val c = holderRef?.bound ?: return@setOnLongClickListener false
                    toggleSelect(c.threadId)
                    true
                }
            }.press(0f)

            val avatarBg = oval(colEmerald)
            val avatarFrame = FrameLayout(this@MainActivity).apply {
                background = avatarBg
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(px(50), px(50))
            }
            val avatarLetter = text("", 20f, 0xFFFFFFFF.toInt(), true).apply { gravity = Gravity.CENTER }
            val avatarIcon = ImageView(this@MainActivity).apply { visibility = View.GONE }
            val avatarPhoto = ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            avatarFrame.addView(avatarLetter, FrameLayout.LayoutParams(-1, -1))
            avatarFrame.addView(avatarIcon, FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
            avatarFrame.addView(avatarPhoto, FrameLayout.LayoutParams(-1, -1))
            row.addView(avatarFrame)

            val contentCol = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(px(14), 0, px(8), 0)
            }
            val top = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
            val titleView = text("", 16f, colText, false).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            }
            top.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))

            val notInContactsView = text(getString(R.string.not_in_contacts), 11f, colSub).apply {
                setPaddingRelative(0, 0, px(6), 0)
                visibility = View.GONE
            }
            top.addView(notInContactsView, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6) })

            val pinIcon = icon(R.drawable.ic_star, colGold, 14).apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd = px(4)
                visibility = View.GONE
            }
            top.addView(pinIcon)

            val muteIcon = icon(R.drawable.ic_bell, colSub, 14).apply {
                alpha = 0.5f
                (layoutParams as LinearLayout.LayoutParams).marginEnd = px(4)
                visibility = View.GONE
            }
            top.addView(muteIcon)

            val simBadge = text("", 10f, colSub, true).apply {
                background = round(colTonal, 8f)
                setPadding(px(6), px(1), px(6), px(1))
                visibility = View.GONE
            }
            top.addView(simBadge, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6) })

            val timeView = text("", 12f, colSub, false)
            top.addView(timeView)
            contentCol.addView(top)

            val bottom = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
            val otpBadge = text("", 12f, colEmerald, true).apply {
                background = round(colTonal, 10f)
                setPadding(px(8), px(2), px(8), px(2))
                visibility = View.GONE
                setOnClickListener {
                    val h = holderRef ?: return@setOnClickListener
                    val c = h.bound ?: return@setOnClickListener
                    val code = h.boundOtp ?: return@setOnClickListener
                    if (selecting) toggleSelect(c.threadId)
                    else {
                        Sms.copySensitive(this@MainActivity, "code", code)
                        toast(R.string.copied)
                    }
                }
            }
            bottom.addView(otpBadge, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6) })

            val snippetView = text("", 14f, colSub, false).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, px(2), 0, 0)
            }
            bottom.addView(snippetView, LinearLayout.LayoutParams(0, -2, 1f))

            val unreadBadge = text("", 11f, 0xFFFFFFFF.toInt(), true).apply {
                gravity = Gravity.CENTER
                background = round(colEmerald, 10f)
                setPadding(px(7), px(2), px(7), px(2))
                visibility = View.GONE
            }
            bottom.addView(unreadBadge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
            contentCol.addView(bottom)
            row.addView(contentCol, LinearLayout.LayoutParams(0, -2, 1f))

            val swipe = SwipeRow(
                this@MainActivity, row, colDayCard,
                R.drawable.ic_call, colOk,
                onRight = { holderRef?.bound?.let { Sahl.callVia(this@MainActivity, it.address) } },
                R.drawable.ic_check, colEmerald,
                onLeft = {
                    val c = holderRef?.bound ?: return@SwipeRow
                    if (c.unread > 0) {
                        if (!Sms.isDefault(this@MainActivity)) { toast(R.string.make_default); return@SwipeRow }
                        markReadLocally(c.threadId)
                        runBg(work = { Sms.markRead(this@MainActivity, c.threadId) })
                    } else if (folder == 0) {
                        Archive.setArchived(this@MainActivity, listOf(c.threadId), true)
                        toast(R.string.archived_toast)
                        filter()
                    } else if (folder == 1) {
                        Archive.setArchived(this@MainActivity, listOf(c.threadId), false)
                        toast(R.string.unarchived_toast)
                        filter()
                    }
                }
            )

            val cardBg = GradientDrawable().apply { setColor(colDayCard) }
            val divider = View(this@MainActivity).apply { setBackgroundColor(colLine) }
            val cardWrap = FrameLayout(this@MainActivity).apply {
                background = cardBg
                clipToOutline = true
                addView(swipe, FrameLayout.LayoutParams(-1, -2))
                addView(divider, FrameLayout.LayoutParams(-1, px(1).coerceAtLeast(1), Gravity.BOTTOM).apply {
                    marginStart = px(76)
                    marginEnd = px(14)
                })
            }
            outer.addView(cardWrap, LinearLayout.LayoutParams(-1, -2).apply {
                marginStart = px(14)
                marginEnd = px(14)
            })

            val bottomSpacer = View(this@MainActivity)
            outer.addView(bottomSpacer, LinearLayout.LayoutParams(-1, px(6)))

            val holder = RowHolder(
                outer, dayHeaderSlot, dayHeaderPill, cardBg, divider, bottomSpacer,
                swipe, row, avatarBg, avatarPhoto, avatarLetter, avatarIcon,
                titleView, notInContactsView, pinIcon, muteIcon, simBadge, timeView,
                otpBadge, snippetView, unreadBadge
            )
            holderRef = holder
            outer.tag = holder
            return holder
        }

        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val holder = (cv?.tag as? RowHolder) ?: createHolder()
            val c = shown[p]
            val title = c.name ?: c.address
            val isSel = c.threadId in selected
            val bold = c.unread > 0
            val posInfo = cardPositions.getOrNull(p)
            val isFirst = posInfo?.isFirstInGroup ?: (p == 0)
            val isLast = posInfo?.isLastInGroup ?: (p == shown.lastIndex)

            if (isFirst && p > 0) {
                holder.dayHeaderSlot.visibility = View.VISIBLE
                holder.dayHeaderPill.text = if (c.pinned) getString(R.string.pinned) else formatInboxDayPill(posInfo?.day ?: SahlDates.dayOf(c.date))
                holder.dayHeaderPill.alpha = 1f
            } else {
                holder.dayHeaderSlot.visibility = View.GONE
            }

            val r = 20f * dp
            val topR = if (isFirst) r else 0f
            val botR = if (isLast) r else 0f
            holder.cardBg.cornerRadii = floatArrayOf(topR, topR, topR, topR, botR, botR, botR, botR)
            holder.divider.visibility = if (isLast) View.GONE else View.VISIBLE
            holder.bottomSpacer.visibility = if (isLast) View.VISIBLE else View.GONE

            holder.bound = c
            holder.swipe.resetSwipe()
            holder.swipe.swipeEnabled = !selecting
            holder.row.setBackgroundColor(if (isSel) colTonal else colDayCard)

            if (isSel) {
                holder.avatarBg.setColor(colEmerald)
                holder.avatarLetter.visibility = View.GONE
                holder.avatarPhoto.visibility = View.GONE
                holder.avatarPhoto.tag = null
                holder.avatarPhoto.setImageDrawable(null)
                holder.avatarIcon.setImageResource(R.drawable.ic_check)
                holder.avatarIcon.imageTintList = tintWhite
                holder.avatarIcon.visibility = View.VISIBLE
            } else {
                holder.avatarBg.setColor(avatarColor(title))
                val letter = if (c.name != null) Norm.section(c.name).let { if (it == "#") "" else it } else ""
                holder.avatarLetter.text = letter
                holder.avatarPhoto.visibility = View.VISIBLE
                if (letter.isEmpty()) {
                    holder.avatarIcon.setImageResource(
                        if (c.group) R.drawable.ic_people
                        else if (c.address.any { it.isLetter() }) R.drawable.ic_work
                        else R.drawable.ic_person_add
                    )
                    holder.avatarIcon.imageTintList = tintAvatarFallback
                    holder.avatarIcon.visibility = View.VISIBLE
                } else {
                    holder.avatarIcon.visibility = View.GONE
                }
                Thumbs.load(this@MainActivity, c.photo, holder.avatarPhoto, holder.avatarLetter)
            }

            holder.titleView.text = title
            holder.titleView.typeface = if (bold) tfBold else tfNormal
            holder.notInContactsView.visibility = if (c.name != null && !c.saved) View.VISIBLE else View.GONE
            holder.pinIcon.visibility = if (c.pinned) View.VISIBLE else View.GONE
            holder.muteIcon.visibility = if (c.muted) View.VISIBLE else View.GONE

            val sim = simLabels[c.subId]
            if (sim != null) {
                holder.simBadge.text = sim
                holder.simBadge.visibility = View.VISIBLE
            } else {
                holder.simBadge.visibility = View.GONE
            }

            holder.timeView.text = stamp(c.date)
            holder.timeView.setTextColor(if (bold) colEmerald else colSub)
            holder.timeView.typeface = if (bold) tfBold else tfNormal

            val code = Sms.otp(c.snippet)
            holder.boundOtp = code
            if (code != null) {
                holder.otpBadge.text = code
                holder.otpBadge.visibility = View.VISIBLE
            } else {
                holder.otpBadge.visibility = View.GONE
            }

            val matchedBody = searchMatches[c.threadId]?.second?.replace('\n', ' ')
            val draft = if (matchedBody == null) Drafts.get(this@MainActivity, c.threadId, c.address).trim().replace('\n', ' ') else ""
            val snippetText: CharSequence = when {
                matchedBody != null -> highlightSearch(matchedBody)
                draft.isNotEmpty() -> {
                    val prefix = getString(R.string.draft_prefix)
                    SpannableString(prefix + draft).apply {
                        setSpan(ForegroundColorSpan(colDanger), 0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                else -> (if (c.outgoing) getString(R.string.you) + " " else "") + c.snippet.replace('\n', ' ')
            }
            holder.snippetView.text = snippetText
            holder.snippetView.setTextColor(if (bold) colText else colSub)

            if (bold) {
                holder.unreadBadge.text = c.unread.toString()
                holder.unreadBadge.visibility = View.VISIBLE
            } else {
                holder.unreadBadge.visibility = View.GONE
            }

            val leftIcon = if (c.unread > 0 || folder != 0) R.drawable.ic_check else R.drawable.ic_history
            val leftCol = if (c.unread > 0 || folder != 0) colEmerald else colGold
            holder.swipe.updateLeft(leftIcon, leftCol)
            return holder.outer
        }
    }
}
