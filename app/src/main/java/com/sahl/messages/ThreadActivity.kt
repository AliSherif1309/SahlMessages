package com.sahl.messages

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Telephony
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.util.Linkify
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.*
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One conversation: bubbles, date separators, and a compose bar with SIM choice. */
class ThreadActivity : SahlActivity() {
    companion object {
        private const val TYPE_SMS_IN = 0
        private const val TYPE_SMS_OUT = 1
        private const val TYPE_MMS_IN = 2
        private const val TYPE_MMS_OUT = 3
        private const val DRAFT_DEBOUNCE_MS = 400L

        private val mmsImageCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
            (Runtime.getRuntime().maxMemory() / 1024L / 16L).toInt().coerceIn(4 * 1024, 24 * 1024)
        ) {
            override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var thread = 0L
    private lateinit var address: String
    private lateinit var list: ListView
    private lateinit var stickyDayPill: TextView
    private lateinit var loadingSpinner: ProgressBar
    private lateinit var input: EditText
    private lateinit var simChip: TextView
    private lateinit var counter: TextView
    private var headerTitleView: TextView? = null
    private lateinit var subtitleView: TextView
    private var msgs: List<Any> = emptyList()          // Msg (SMS) or MmsMsg (picture/group)
    private var memberNames: Map<String, String> = emptyMap()
    private val adapter = Bubbles()
    private var scrollToBottomOnNextLoad = true
    private var members: List<String> = emptyList()
    private val group get() = members.size > 1
    private var image: Uri? = null
    private lateinit var attachBox: LinearLayout
    private lateinit var undoBar: LinearLayout
    private lateinit var schedBox: LinearLayout
    private var pendingSend: Runnable? = null
    private lateinit var suggestBox: LinearLayout
    private lateinit var kindRepliesScroll: HorizontalScrollView
    private lateinit var kindRepliesBox: LinearLayout
    private lateinit var kindRepliesToggle: FrameLayout
    private var kindRepliesExpanded = false
    private var prayerState = SahlPrayerStateClient.fallbackState(SahlPrayerStateClient.isFridayToday())
    private lateinit var warnBox: TextView
    private var sims: List<Sim> = emptyList()
    private var subId = -1
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private var searchQuery = ""
    private var matchPositions: List<Int> = emptyList()
    private var matchIndex = -1
    private var highlightMsgId = -1L
    private var highlightActive = false
    private var isSavedContact = false
    private var resolvedName: String? = null
    private var menuLoading = false
    private var loadGeneration = 0
    private var metaGeneration = 0
    private var hasMoreOlder = false
    private var isLoadingOlder = false
    private var pendingJumpDay: LocalDate? = null
    private val spinnerController = LoadingSpinnerController(500L)
    private var lastWarnText: String? = null
    private var lastSuggestions: List<String> = emptyList()
    private var markedReadForThread = -1L
    private val observerGuard = SelfWriteObserverGuard()
    private val clearHighlight = Runnable { highlightActive = false; adapter.notifyDataSetChanged() }
    private val saveDraftRunnable = Runnable { saveDraftNow() }
    private val showLoadingRunnable = Runnable {
        if (::loadingSpinner.isInitialized && spinnerController.onDelayElapsed(msgs.isNotEmpty())) {
            loadingSpinner.visibility = View.VISIBLE
        }
    }

    private fun hideLoadingSpinner() {
        main.removeCallbacks(showLoadingRunnable)
        spinnerController.onLoadFinished()
        if (::loadingSpinner.isInitialized) loadingSpinner.visibility = View.GONE
    }

    private data class SmartChipMeta(
        val otp: String?,
        val whenAt: java.time.LocalDateTime?,
        val mapsUri: Uri?,
        val track: Assist.Track?,
        val iban: String?,
        val ref: String?,
        val urls: List<Pair<String, String>>
    )
    private val smartChipCache = LruCache<Long, SmartChipMeta>(200)
    private var vaultVerified = false
    private var contactsReceiverRegistered = false
    private val contactsReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            if (intent?.getStringExtra(Sahl.EXTRA_EVENT) == Sahl.EVENT_CONTACTS_CHANGED) {
                Names.clear()
                if (thread > 0L && msgs.isNotEmpty()) loadAsyncMetadata(thread, msgs)
            }
        }
    }
    private var remoteSearchGen = 0
    private var remoteMatchIds: List<Long> = emptyList()
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = onChange(selfChange, null)
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (observerGuard.shouldIgnoreObserverChange(SystemClock.elapsedRealtime(), uri?.toString())) return
            main.removeCallbacks(reload)
            main.postDelayed(reload, 250)
        }
    }
    private val reload = Runnable { load() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        address = intent.getStringExtra("address") ?: ""
        thread = intent.getLongExtra("thread", 0L)
        members = address.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        // Immediate non-blocking render from memory cache or inbox intent extras; full lookup runs asynchronously below.
        val cachedInfo = if (group) null else Names.cachedInfo(address)
        val intentName = intent.getStringExtra("cached_name")?.takeIf { it.isNotBlank() }
        val intentSaved = intent.getBooleanExtra("cached_saved", false)
        val initialName = if (group) Sms.groupName(this, members, lookupContacts = false) else (cachedInfo?.name ?: intentName)
        resolvedName = initialName
        isSavedContact = group || (cachedInfo?.saved == true) || intentSaved

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col(R.color.bg)) }
        val hdr = header(initialName ?: address, true, listOf(
            R.drawable.ic_calendar to { openThreadCalendarSheet() },
            R.drawable.ic_search to { toggleSearch() },
            R.drawable.ic_call to { Sahl.callVia(this, address) },
            R.drawable.ic_more to { menu() }
        ), large = false)
        headerTitleView = (0 until hdr.childCount).map { hdr.getChildAt(it) }.firstOrNull { it is TextView } as? TextView
        root.addView(hdr)

        searchBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = round(col(R.color.tonal), 18f, col(R.color.line))
            setPadding(px(12), px(4), px(6), px(4))
            visibility = View.GONE
        }
        searchInput = EditText(this).apply {
            hint = getString(R.string.search_thread_hint); background = null; typeface = font; textSize = 15f; isSingleLine = true
            setTextColor(col(R.color.text)); setHintTextColor(col(R.color.sub))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    searchQuery = s?.toString() ?: ""
                    recomputeMatches(jumpToLatest = true)
                }
            })
        }
        searchCount = text("", 12f, col(R.color.sub), true).apply { setPadding(px(6), 0, px(6), 0) }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, -2, 1f))
        searchBar.addView(searchCount)
        searchBar.addView(text("↑", 16f, col(R.color.emerald), true).apply {
            setPadding(px(10), px(6), px(10), px(6)); setOnClickListener { stepMatch(-1) }
        }.press(12f))
        searchBar.addView(text("↓", 16f, col(R.color.emerald), true).apply {
            setPadding(px(10), px(6), px(10), px(6)); setOnClickListener { stepMatch(1) }
        }.press(12f))
        searchBar.addView(iconButton(R.drawable.ic_close, 0, col(R.color.sub), 34, 18) { closeSearch() })
        root.addView(searchBar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(2), px(12), px(4)) })

        subtitleView = text("", 12f, col(R.color.sub)).apply {
            gravity = Gravity.CENTER
            setPadding(px(12), 0, px(12), px(4))
            visibility = View.GONE
        }
        root.addView(subtitleView, LinearLayout.LayoutParams(-1, -2))
        updateHeaderSubtitle(initialName, isSavedContact)

        warnBox = text("", 13f, col(R.color.danger_fg), true).apply {
            background = round(col(R.color.danger_bg), 14f, col(R.color.danger))
            setPadding(px(14), px(10), px(14), px(10))
            visibility = View.GONE
        }
        root.addView(warnBox, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(4), px(12), px(4)) })

        list = ListView(this).apply {
            divider = null; selector = ColorDrawable(0); isStackFromBottom = true
            transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL; clipToPadding = false; setPadding(0, px(38), 0, px(8))
            adapter = this@ThreadActivity.adapter
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
                override fun onScroll(view: AbsListView?, firstVisibleItem: Int, visibleItemCount: Int, totalItemCount: Int) {
                    updateThreadStickyPill()
                    if (firstVisibleItem <= 5 && totalItemCount > 0 && hasMoreOlder && !isLoadingOlder && !spinnerController.isLoading) {
                        loadOlderMessages()
                    }
                }
            })
        }
        stickyDayPill = text("", 12f, col(R.color.emerald), true).apply {
            background = round(col(R.color.day_pill_bg), 16f, col(R.color.day_pill_border))
            setPadding(px(14), px(5), px(14), px(5))
            elevation = 2f * dp
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
            setOnClickListener { openThreadCalendarSheet() }
        }
        loadingSpinner = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = View.GONE
        }
        val listContainer = FrameLayout(this).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(stickyDayPill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = px(6)
                marginStart = px(16)
                marginEnd = px(16)
            })
            addView(loadingSpinner, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        root.addView(listContainer, LinearLayout.LayoutParams(-1, 0, 1f))

        // Scheduled messages for this chat
        schedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), 0, px(12), 0) }
        root.addView(schedBox)
        // "Sending… Undo" bar
        undoBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = round(col(R.color.tonal), 18f, col(R.color.line)); visibility = View.GONE
            setPadding(px(16), px(8), px(8), px(8))
            addView(text(getString(R.string.sending_soon), 14f), LinearLayout.LayoutParams(0, -2, 1f))
            addView(pillButton(getString(R.string.undo), PillStyle.TONAL, compact = true) { undo() })
        }
        root.addView(undoBar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(4), px(12), 0) })
        // Quick reply suggestions
        suggestBox = LinearLayout(this).apply { setPaddingRelative(px(12), px(4), px(12), px(2)) }
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(suggestBox) })
        // Attached photo preview
        attachBox = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(px(16), px(6), px(16), 0) }
        root.addView(attachBox)

        // Optional kind quick-reply strip (collapsed by default)
        kindRepliesBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(px(12), px(4), px(12), px(2))
        }
        kindRepliesScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(kindRepliesBox)
        }
        root.addView(kindRepliesScroll)

        // Compose bar
        val bar = LinearLayout(this).apply { gravity = Gravity.BOTTOM; setPadding(px(10), px(6), px(10), px(10)) }
        bar.addView(iconButton(R.drawable.ic_add, 0, col(R.color.emerald), 42, 22) { pickImage() },
            LinearLayout.LayoutParams(px(42), px(42)).apply { marginEnd = px(2); bottomMargin = px(5) })
        bar.addView(iconButton(R.drawable.ic_note, 0, col(R.color.emerald), 38, 20) { showSnippets() },
            LinearLayout.LayoutParams(px(38), px(38)).apply { marginEnd = px(2); bottomMargin = px(7) })
        kindRepliesToggle = iconButton(R.drawable.ic_moon, 0, col(R.color.emerald), 38, 19) { toggleKindReplies() }.apply {
            contentDescription = getString(R.string.kind_replies_toggle)
            visibility = View.GONE
        }
        bar.addView(kindRepliesToggle, LinearLayout.LayoutParams(px(38), px(38)).apply { marginEnd = px(4); bottomMargin = px(7) })
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(col(R.color.tonal), 24f, col(R.color.line))
            setPaddingRelative(px(16), px(4), px(10), px(4))
        }
        input = EditText(this).apply {
            hint = getString(R.string.type_message); background = null; typeface = font; textSize = 16f; maxLines = 6
            setTextColor(col(R.color.text)); setHintTextColor(col(R.color.sub)); setPadding(0, px(10), 0, px(10))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    updateCounter()
                    scheduleDraftSave()
                }
            })
        }
        box.addView(input)
        val meta = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, px(2)) }
        simChip = text("", 11f, col(R.color.emerald), true).apply {
            background = round(col(R.color.card), 10f, col(R.color.line)); setPadding(px(8), px(2), px(8), px(2)); visibility = View.GONE
            setOnClickListener { nextSim() }
        }.press(10f)
        counter = text("", 11f, col(R.color.sub))
        meta.addView(simChip); meta.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)); meta.addView(counter)
        box.addView(meta)
        bar.addView(box, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(iconButton(R.drawable.ic_send, col(R.color.emerald), 0xFFFFFFFF.toInt(), 48, 21) { send() }.apply {
            setOnLongClickListener { sendLater(); true }
        }, LinearLayout.LayoutParams(px(48), px(48)).apply { marginStart = px(6); bottomMargin = px(2) })
        root.addView(bar)
        updateKindRepliesVisibility()
        setContentView(root)
        if (Build.VERSION.SDK_INT < 30) {
            @Suppress("DEPRECATION")
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

        val isInitiallyLocked = thread > 0L && ChatVault.isLockedThread(this, thread) && !ChatVault.unlocked()
        if (isInitiallyLocked) {
            vaultVerified = false
            ChatVault.unlock(this, ok = {
                vaultVerified = true
                if (thread > 0L) load()
            }, onCancel = {
                finish()
            })
        } else {
            vaultVerified = true
        }

        val bodyExtra = intent.getStringExtra("body")
        if (bodyExtra != null) {
            input.setText(bodyExtra)
        } else {
            val draft = Drafts.get(this, thread, address)
            if (draft.isNotEmpty()) {
                input.setText(draft)
                input.setSelection(draft.length)
            }
        }
        highlightMsgId = intent.getLongExtra("highlight_msg_id", -1L)
        intent.getStringExtra("search_query")?.takeIf { it.isNotBlank() }?.let { q ->
            searchQuery = q
            searchBar.visibility = View.VISIBLE
            searchInput.setText(q)
        }
        if (thread > 0L && vaultVerified) {
            ThreadMemoryCache.get(thread)?.let { cached ->
                msgs = cached.items
                hasMoreOlder = cached.hasMoreOlder
                memberNames = cached.memberNames
                adapter.notifyDataSetChanged()
                if (msgs.isNotEmpty() && highlightMsgId <= 0L && searchQuery.isBlank()) {
                    scrollToBottomOnNextLoad = false
                    list.setSelection(msgs.lastIndex)
                }
            }
        }
        sims = Sms.sims(this)
        val rememberedSub = Prefs.lastSub(this, thread)
        subId = if (rememberedSub >= 0) rememberedSub else Sms.defaultSub()
        if (sims.size > 1) { simChip.visibility = View.VISIBLE; if (sims.none { it.subId == subId }) subId = sims[0].subId; showSim() }

        // Resolve thread ID and contact metadata off the main thread.
        val initialThread = thread
        runBg({
            val resolvedThread = if (initialThread == 0L && address.isNotBlank()) {
                if (group) try { Telephony.Threads.getOrCreateThreadId(applicationContext, members.toSet()) } catch (_: Exception) { 0L }
                else Sms.existingThreadFor(applicationContext, address)
            } else initialThread
            val info = if (group) null else Names.info(applicationContext, address)
            val name = if (group) Sms.groupName(applicationContext, members, lookupContacts = true) else info?.name
            val saved = group || (info?.saved == true)
            Triple(resolvedThread, name, saved)
        }) { (resolvedThread, name, saved) ->
            val threadJustFound = thread == 0L && resolvedThread > 0L
            if (threadJustFound) thread = resolvedThread
            val savedChanged = isSavedContact != saved
            resolvedName = name
            isSavedContact = saved
            headerTitleView?.text = name ?: address
            updateHeaderSubtitle(name, saved)
            if (threadJustFound && bodyExtra == null && input.text.isEmpty()) {
                val draft = Drafts.get(this, thread, address)
                if (draft.isNotEmpty()) {
                    input.setText(draft)
                    input.setSelection(draft.length)
                }
            }
            if (threadJustFound) load()
            else if (savedChanged && msgs.isNotEmpty()) adapter.notifyDataSetChanged()
        }
    }

    private fun updateHeaderSubtitle(name: String?, saved: Boolean) {
        when {
            group -> {
                subtitleView.text = getString(R.string.group_of, members.size)
                subtitleView.visibility = View.VISIBLE
            }
            saved || address.any { it.isLetter() } -> {
                subtitleView.visibility = View.GONE
            }
            else -> {
                subtitleView.text = listOfNotNull(
                    if (name != null) address else null,
                    getString(R.string.not_in_contacts),
                    Countries.of(address, Sahl.countryCode(this), rtl)
                ).joinToString("  ·  ")
                subtitleView.visibility = View.VISIBLE
            }
        }
    }

    private fun scheduleDraftSave() {
        main.removeCallbacks(saveDraftRunnable)
        main.postDelayed(saveDraftRunnable, DRAFT_DEBOUNCE_MS)
    }

    private fun saveDraftNow() {
        main.removeCallbacks(saveDraftRunnable)
        Drafts.save(this, thread, address, input.text.toString())
    }

    private fun clearDraftNow() {
        main.removeCallbacks(saveDraftRunnable)
        Drafts.clear(this, thread, address)
    }

    override fun onResume() {
        super.onResume()
        contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
        contentResolver.registerContentObserver(Telephony.MmsSms.CONTENT_URI, true, observer)
        if (!contactsReceiverRegistered) {
            val filter = android.content.IntentFilter(Sahl.ACTION_EVENT)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(contactsReceiver, filter, Sahl.PERMISSION, null, android.content.Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(contactsReceiver, filter, Sahl.PERMISSION, null)
            }
            contactsReceiverRegistered = true
        }
        refreshPrayerState()
        if (vaultVerified) load()
    }

    private fun refreshPrayerState() {
        updateKindRepliesVisibility()
        SahlPrayerStateClient.queryAsync(this) { state ->
            if (isFinishing || isDestroyed) return@queryAsync
            prayerState = state
            updateKindRepliesVisibility()
        }
    }

    private fun updateKindRepliesVisibility() {
        if (!::kindRepliesToggle.isInitialized) return
        val allowed = SahlPrayerStateClient.shouldShowQuickReplies(
            localEnabled = SahlPrayerStateClient.isLocalEnabled(this),
            state = prayerState
        )
        kindRepliesToggle.visibility = if (allowed) View.VISIBLE else View.GONE
        if (!allowed) {
            kindRepliesExpanded = false
            kindRepliesScroll.visibility = View.GONE
        } else if (kindRepliesExpanded) {
            renderKindReplyChips()
            kindRepliesScroll.visibility = View.VISIBLE
        }
        syncKindRepliesToggleStyle()
    }

    private fun syncKindRepliesToggleStyle() {
        if (!::kindRepliesToggle.isInitialized) return
        val iconView = kindRepliesToggle.getChildAt(0) as? ImageView
        if (kindRepliesExpanded) {
            kindRepliesToggle.background = round(col(R.color.tonal), 19f, col(R.color.gold))
            iconView?.imageTintList = android.content.res.ColorStateList.valueOf(col(R.color.gold))
        } else {
            kindRepliesToggle.background = oval(0)
            iconView?.imageTintList = android.content.res.ColorStateList.valueOf(col(R.color.emerald))
        }
    }

    private fun toggleKindReplies() {
        val allowed = SahlPrayerStateClient.shouldShowQuickReplies(
            localEnabled = SahlPrayerStateClient.isLocalEnabled(this),
            state = prayerState
        )
        if (!allowed) {
            kindRepliesExpanded = false
            kindRepliesScroll.visibility = View.GONE
            syncKindRepliesToggleStyle()
            return
        }
        kindRepliesExpanded = !kindRepliesExpanded
        if (kindRepliesExpanded) {
            renderKindReplyChips()
            kindRepliesScroll.visibility = View.VISIBLE
            kindRepliesScroll.post {
                kindRepliesScroll.fullScroll(if (rtl) View.FOCUS_RIGHT else View.FOCUS_LEFT)
            }
        } else {
            kindRepliesScroll.visibility = View.GONE
        }
        syncKindRepliesToggleStyle()
    }

    private fun renderKindReplyChips() {
        val isArabic = resources.configuration.locales[0].language == "ar"
        val chips = KindQuickReplies.chipsFor(isArabic, prayerState)
        kindRepliesBox.removeAllViews()
        for (chip in chips) {
            val highlighted = KindQuickReplies.isContextHighlighted(chip, isArabic, prayerState)
            val bg = if (highlighted) col(R.color.day_card) else col(R.color.tonal)
            val stroke = if (highlighted) col(R.color.gold) else col(R.color.line)
            val fg = if (highlighted) col(R.color.emerald) else col(R.color.text)
            kindRepliesBox.addView(
                text(chip, 13f, fg, highlighted).apply {
                    background = round(bg, 16f, stroke)
                    setPadding(px(14), px(7), px(14), px(7))
                    setOnClickListener {
                        input.setText(chip)
                        input.setSelection(chip.length)
                        kindRepliesExpanded = false
                        kindRepliesScroll.visibility = View.GONE
                        syncKindRepliesToggleStyle()
                    }
                }.press(16f),
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6) }
            )
        }
    }

    override fun onPause() {
        super.onPause()
        contentResolver.unregisterContentObserver(observer)
        if (contactsReceiverRegistered) {
            try { unregisterReceiver(contactsReceiver) } catch (_: Exception) { }
            contactsReceiverRegistered = false
        }
        saveDraftNow()
    }

    override fun onDestroy() {
        super.onDestroy()
        pendingJumpDay = null
        hideLoadingSpinner()
        main.removeCallbacks(saveDraftRunnable)
        main.removeCallbacks(reload)
        main.removeCallbacks(clearHighlight)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (searchBar.visibility == View.VISIBLE) closeSearch() else super.onBackPressed()
    }

    private fun showSim() { simChip.text = sims.firstOrNull { it.subId == subId }?.label ?: "SIM" }
    private fun nextSim() {
        if (sims.size < 2) return
        val i = sims.indexOfFirst { it.subId == subId }
        subId = sims[(i + 1) % sims.size].subId
        Prefs.setLastSub(this, thread, subId)
        showSim()
    }

    private fun updateCounter() {
        val t = input.text.toString()
        if (t.length < 100) { counter.text = ""; return }
        val parts = try { android.telephony.SmsMessage.calculateLength(t, false) } catch (e: Exception) { null }
        counter.text = if (parts != null) "${parts[2]} / ${parts[0]}" else ""
    }

    private data class AsyncMetaResult(
        val warn: String?,
        val sugg: List<String>,
        val resolvedMemberNames: Map<String, String>
    )

    private fun isAtBottom(): Boolean {
        if (msgs.isEmpty() || list.count == 0) return true
        if (list.lastVisiblePosition < list.count - 1) return false
        val lastChild = list.getChildAt(list.childCount - 1) ?: return true
        return lastChild.bottom <= list.height - list.paddingBottom + px(24)
    }

    private fun hasUnreadIn(items: List<Any>): Boolean {
        for (item in items) {
            when (item) {
                is Msg -> if (!item.read && !item.outgoing) return true
                is MmsMsg -> if (!item.read && !item.outgoing) return true
            }
        }
        return false
    }

    private fun load() {
        val tid = thread
        if (tid == 0L) {
            hideLoadingSpinner()
            return
        }
        val gen = ++loadGeneration
        val spinnerDelay = spinnerController.onLoadStarted(msgs.isNotEmpty())
        if (spinnerDelay != null) {
            main.removeCallbacks(showLoadingRunnable)
            main.postDelayed(showLoadingRunnable, spinnerDelay)
        } else {
            hideLoadingSpinner()
        }
        ThreadUrgentLoader.executor.execute {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE)
            } catch (_: Throwable) { }
            val app = applicationContext
            try {
                // 1. SMS-first fast path (joins tap-time prefetch if already in flight) without waiting on Sahl.io or MMS.
                val smsPage = ThreadUrgentLoader.fetchSmsFirstPage(app, tid, ThreadPageMerger.INITIAL_PAGE_SIZE)
                val smsPassHadMessages = smsPage.items.isNotEmpty()
                if (gen != loadGeneration || tid != thread) return@execute

                postUi {
                    try {
                        if (gen != loadGeneration || tid != thread) return@postUi
                        val smsFirstPage = ThreadPageMerger.mergeSmsFirstPass(
                            existing = msgs,
                            sms = smsPage.items,
                            smsHasMore = smsPage.hasMore,
                            existingHasMore = hasMoreOlder,
                            pageSize = ThreadPageMerger.INITIAL_PAGE_SIZE
                        )
                        applyLoadedPage(tid, smsFirstPage, emptyMap(), isFinalPass = false)
                    } finally {
                        if (gen == loadGeneration) hideLoadingSpinner()
                    }
                }

                if (gen != loadGeneration || tid != thread) return@execute

                // 2. Secondary async pass: load MMS for this thread and merge if any exist.
                val mmsPage = try {
                    Mms.inThreadPage(app, tid, ThreadPageMerger.INITIAL_PAGE_SIZE)
                } catch (_: Throwable) {
                    Mms.MmsPage(emptyList(), false)
                }
                if (gen != loadGeneration || tid != thread) return@execute

                val merged = ThreadPageMerger.mergeInitialPage(
                    smsPage.items,
                    smsPage.hasMore,
                    mmsPage.items,
                    mmsPage.hasMore,
                    ThreadPageMerger.INITIAL_PAGE_SIZE
                )
                val cachedNames = HashMap<String, String>()
                if (group) {
                    for (item in merged.items) {
                        if (item is MmsMsg) {
                            val from = item.from
                            if (!item.outgoing && from != null && !cachedNames.containsKey(from)) {
                                Names.cached(from).first?.let { cachedNames[from] = it }
                            }
                        }
                    }
                }
                postUi {
                    try {
                        if (gen != loadGeneration || tid != thread) return@postUi
                        applyLoadedPage(tid, merged, cachedNames, isFinalPass = true, previousPassEmpty = !smsPassHadMessages)
                    } finally {
                        if (gen == loadGeneration) hideLoadingSpinner()
                    }
                }
            } catch (_: Throwable) {
                postUi {
                    if (gen == loadGeneration) {
                        spinnerController.onLoadError()
                        hideLoadingSpinner()
                    }
                }
            }
        }
    }

    private fun applyLoadedPage(
        tid: Long,
        loadedPage: MergedPage,
        cachedMemberNames: Map<String, String>,
        isFinalPass: Boolean,
        previousPassEmpty: Boolean = false
    ) {
        val wasAtBottom = isAtBottom()
        val nextPage = if (msgs.isEmpty()) {
            loadedPage
        } else {
            ThreadPageMerger.mergeRefresh(msgs, loadedPage.items, hasMoreOlder, loadedPage.hasMoreOlder)
        }
        val contentChanged = ThreadPageMerger.hasContentChanged(msgs, nextPage.items)
        val mergedNames = if (cachedMemberNames.isEmpty()) memberNames else (memberNames + cachedMemberNames)
        val namesChanged = mergedNames != memberNames

        if (contentChanged || namesChanged || (msgs.isEmpty() && isFinalPass)) {
            val preserveAnchor = !wasAtBottom && !scrollToBottomOnNextLoad && msgs.isNotEmpty()
            val firstPos = if (preserveAnchor) list.firstVisiblePosition else 0
            val firstTop = if (preserveAnchor) (list.getChildAt(0)?.top ?: 0) else 0
            if (preserveAnchor) list.transcriptMode = ListView.TRANSCRIPT_MODE_DISABLED

            msgs = nextPage.items
            hasMoreOlder = nextPage.hasMoreOlder
            memberNames = mergedNames
            if (contentChanged || namesChanged) {
                adapter.notifyDataSetChanged()
            }

            if (preserveAnchor) {
                list.setSelectionFromTop(firstPos.coerceIn(0, (msgs.size - 1).coerceAtLeast(0)), firstTop)
                list.transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL
            }
        } else {
            hasMoreOlder = nextPage.hasMoreOlder
        }

        if (msgs.isNotEmpty() || isFinalPass) {
            ThreadMemoryCache.put(tid, CachedThread(msgs, hasMoreOlder, memberNames))
        }
        renderScheduled()

        var jumped = false
        if (highlightMsgId > 0L) {
            val idx = msgs.indexOfFirst { (it is Msg && it.id == highlightMsgId) || (it is MmsMsg && it.id == highlightMsgId) }
            if (idx >= 0) {
                highlightActive = true
                jumped = true
                scrollToBottomOnNextLoad = false
                adapter.notifyDataSetChanged()
                list.post { list.setSelection(idx) }
                main.removeCallbacks(clearHighlight)
                main.postDelayed(clearHighlight, 2200L)
            } else if (isFinalPass && hasMoreOlder) {
                jumped = true
                scrollToBottomOnNextLoad = false
                loadOlderMessages()
            }
        }
        if (searchQuery.isNotBlank() && (!isFinalPass || contentChanged)) {
            recomputeMatches(jumpToLatest = highlightMsgId <= 0L)
            jumped = true
        }
        if (!jumped && (scrollToBottomOnNextLoad || wasAtBottom) && msgs.isNotEmpty() && (!isFinalPass || contentChanged)) {
            scrollToBottomOnNextLoad = false
            list.post { if (msgs.isNotEmpty()) list.setSelection(msgs.lastIndex) }
        }

        if (!isFinalPass) {
            if (msgs.isNotEmpty()) {
                loadAsyncMetadata(tid, msgs)
                scheduleDeferredMarkRead(tid, msgs)
            }
        } else if (contentChanged || namesChanged || previousPassEmpty) {
            loadAsyncMetadata(tid, msgs)
            scheduleDeferredMarkRead(tid, msgs)
        }
    }

    private fun loadOlderMessages() {
        val tid = thread
        if (tid == 0L || isLoadingOlder || !hasMoreOlder || msgs.isEmpty()) return
        isLoadingOlder = true
        val snapshot = msgs
        val (smsBefore, smsExclude) = ThreadPageMerger.oldestBoundaryForSms(snapshot)
        val (mmsBefore, mmsExclude) = ThreadPageMerger.oldestBoundaryForMms(snapshot)
        runBg({
            val app = applicationContext
            val olderSmsPage = if (smsBefore != null) {
                try {
                    Sms.messagesPage(app, tid, ThreadPageMerger.OLDER_PAGE_SIZE, smsBefore, smsExclude)
                } catch (_: Exception) {
                    Sms.SmsPage(emptyList(), false)
                }
            } else {
                Sms.SmsPage(emptyList(), false)
            }
            val olderMmsPage = if (mmsBefore != null) {
                try {
                    Mms.inThreadPage(app, tid, ThreadPageMerger.OLDER_PAGE_SIZE, mmsBefore, mmsExclude)
                } catch (_: Exception) {
                    Mms.MmsPage(emptyList(), false)
                }
            } else {
                Mms.MmsPage(emptyList(), false)
            }
            ThreadPageMerger.mergeOlderPage(
                snapshot,
                olderSmsPage.items,
                olderSmsPage.hasMore,
                olderMmsPage.items,
                olderMmsPage.hasMore,
                ThreadPageMerger.OLDER_PAGE_SIZE
            )
        }) { res ->
            isLoadingOlder = false
            if (tid != thread) return@runBg
            if (res.addedCount > 0) {
                val firstPos = list.firstVisiblePosition
                val firstTop = list.getChildAt(0)?.top ?: 0
                list.transcriptMode = ListView.TRANSCRIPT_MODE_DISABLED

                msgs = res.merged
                hasMoreOlder = res.hasMoreOlder
                adapter.notifyDataSetChanged()
                list.setSelectionFromTop(firstPos + res.addedCount, firstTop)
                list.transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL

                ThreadMemoryCache.put(tid, CachedThread(msgs, hasMoreOlder, memberNames))
                if (searchQuery.isNotBlank()) recomputeMatches(jumpToLatest = false)
                if (highlightMsgId > 0L) {
                    val idx = msgs.indexOfFirst { (it is Msg && it.id == highlightMsgId) || (it is MmsMsg && it.id == highlightMsgId) }
                    if (idx >= 0) {
                        highlightActive = true
                        adapter.notifyDataSetChanged()
                        list.post { list.setSelection(idx) }
                        main.removeCallbacks(clearHighlight)
                        main.postDelayed(clearHighlight, 2200L)
                    } else if (hasMoreOlder) {
                        loadOlderMessages()
                    }
                }
                pendingJumpDay?.let { resolvePendingJumpDay(it) }
                loadAsyncMetadata(tid, msgs)
            } else {
                hasMoreOlder = res.hasMoreOlder
                pendingJumpDay?.let { resolvePendingJumpDay(it) }
            }
        }
    }

    private fun loadAsyncMetadata(tid: Long, items: List<Any>) {
        val metaGen = ++metaGeneration
        val currentMemberNames = memberNames
        runBg({
            val app = applicationContext
            val namesMap = HashMap<String, String>(currentMemberNames)
            if (group) {
                for (item in items) {
                    if (item is MmsMsg) {
                        val from = item.from
                        if (!item.outgoing && from != null && !namesMap.containsKey(from)) {
                            namesMap[from] = Names.of(app, from).first ?: from
                        }
                    }
                }
            }
            val lastInSms = items.lastOrNull { it is Msg && !it.outgoing } as? Msg
            val known = group || Names.info(app, address).name != null
            val warn = if (lastInSms != null && !group) Assist.warning(app, address, lastInSms.body, known) else null
            val lastIsIncoming = items.lastOrNull().let { it is Msg && !it.outgoing }
            val sugg = if (lastIsIncoming) Assist.suggestions(app, lastInSms?.body) else emptyList()
            AsyncMetaResult(warn, sugg, namesMap)
        }) { meta ->
            if (metaGen != metaGeneration || tid != thread) return@runBg
            if (meta.resolvedMemberNames != memberNames) {
                memberNames = meta.resolvedMemberNames
                adapter.notifyDataSetChanged()
                ThreadMemoryCache.put(tid, CachedThread(msgs, hasMoreOlder, memberNames))
            }
            if (meta.warn != lastWarnText) {
                lastWarnText = meta.warn
                warnBox.text = meta.warn ?: ""
                warnBox.visibility = if (meta.warn != null) View.VISIBLE else View.GONE
            }
            if (meta.sugg != lastSuggestions) {
                lastSuggestions = meta.sugg
                suggestBox.removeAllViews()
                if (input.text.isEmpty()) {
                    for (q in meta.sugg) {
                        suggestBox.addView(
                            text(q, 13f, col(R.color.emerald), true).apply {
                                background = round(col(R.color.tonal), 16f, col(R.color.line))
                                setPadding(px(14), px(7), px(14), px(7))
                                setOnClickListener { input.setText(q); input.setSelection(q.length); suggestBox.removeAllViews() }
                            }.press(16f),
                            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6) }
                        )
                    }
                }
            }
        }
    }

    private fun scheduleDeferredMarkRead(tid: Long, items: List<Any>) {
        if (markedReadForThread == tid && !hasUnreadIn(items)) return
        markedReadForThread = tid
        list.post {
            if (isFinishing || isDestroyed || tid != thread) return@post
            Sahl.io.execute {
                val app = applicationContext
                observerGuard.beginSelfWrite(SystemClock.elapsedRealtime())
                val changed = try {
                    Sms.markReadCount(app, tid) > 0
                } catch (_: Exception) {
                    false
                }
                observerGuard.finishSelfWrite(SystemClock.elapsedRealtime(), changed)
            }
        }
    }

    private fun toggleSearch() {
        if (searchBar.visibility == View.VISIBLE) closeSearch()
        else {
            searchBar.visibility = View.VISIBLE
            searchInput.requestFocus()
        }
    }

    private fun closeSearch() {
        searchBar.visibility = View.GONE
        searchInput.setText("")
        searchQuery = ""
        matchPositions = emptyList()
        matchIndex = -1
        highlightActive = false
        searchCount.text = ""
        adapter.notifyDataSetChanged()
    }

    private fun bodyOf(o: Any): String = if (o is Msg) o.body else (o as MmsMsg).text

    private fun recomputeMatches(jumpToLatest: Boolean) {
        val q = Norm.text(searchQuery).trim()
        if (q.isEmpty()) {
            remoteSearchGen++
            remoteMatchIds = emptyList()
            matchPositions = emptyList()
            matchIndex = -1
            searchCount.text = ""
            adapter.notifyDataSetChanged()
            return
        }
        matchPositions = msgs.indices.filter { Norm.text(bodyOf(msgs[it])).contains(q) }
        if (matchPositions.isEmpty()) {
            matchIndex = -1
            searchCount.text = getString(R.string.no_matches)
            adapter.notifyDataSetChanged()
        } else {
            if (jumpToLatest || matchIndex !in matchPositions.indices) {
                matchIndex = matchPositions.lastIndex
            }
            jumpToMatch()
        }
        // Also search full SQLite SMS history for older pages not yet loaded
        val tid = thread
        val rawQ = searchQuery.trim()
        if (tid > 0L && hasMoreOlder && rawQ.length >= 2) {
            val gen = ++remoteSearchGen
            runBg({
                val ids = ArrayList<Long>()
                try {
                    contentResolver.query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms._ID),
                        "${Telephony.Sms.THREAD_ID}=? AND ${Telephony.Sms.BODY} LIKE ?",
                        arrayOf(tid.toString(), "%$rawQ%"),
                        "${Telephony.Sms.DATE} DESC"
                    )?.use { cur ->
                        while (cur.moveToNext() && ids.size < 100) ids.add(cur.getLong(0))
                    }
                } catch (_: Exception) { }
                ids
            }) { ids ->
                if (gen != remoteSearchGen || searchQuery.trim() != rawQ) return@runBg
                remoteMatchIds = ids
                if (ids.isNotEmpty() && matchPositions.isEmpty()) {
                    highlightMsgId = ids.first()
                    scrollToBottomOnNextLoad = false
                    loadOlderMessages()
                } else if (ids.size > matchPositions.size && matchPositions.isNotEmpty()) {
                    searchCount.text = "${matchIndex + 1} / ${maxOf(matchPositions.size, ids.size)}"
                }
            }
        }
    }

    private fun stepMatch(delta: Int) {
        if (matchPositions.isEmpty()) return
        matchIndex = (matchIndex + delta + matchPositions.size) % matchPositions.size
        jumpToMatch()
    }

    private fun jumpToMatch() {
        if (matchIndex !in matchPositions.indices) return
        val pos = matchPositions[matchIndex]
        searchCount.text = "${matchIndex + 1} / ${matchPositions.size}"
        highlightActive = true
        list.setSelection(pos)
        adapter.notifyDataSetChanged()
        main.removeCallbacks(clearHighlight)
        main.postDelayed(clearHighlight, 2200L)
    }

    private fun highlightText(body: String): CharSequence {
        val q = searchQuery.trim()
        if (q.isEmpty()) return body
        val ranges = Norm.findNormalizedRanges(body, q)
        if (ranges.isEmpty()) return body
        val sp = SpannableString(body)
        val bg = col(R.color.gold)
        val fg = 0xFF1B2A26.toInt()
        for (r in ranges) {
            sp.setSpan(BackgroundColorSpan(bg), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(ForegroundColorSpan(fg), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    private fun send() {
        val t = input.text.toString()
        val img = image
        if (t.isBlank() && img == null) return
        if (!Sms.isDefault(this)) { toast(R.string.make_default); return }
        input.setText(""); clearImage()
        clearDraftNow()
        Archive.unarchive(this, thread)
        scrollToBottomOnNextLoad = true
        val sub = subId
        val job = Runnable {
            undoBar.visibility = View.GONE; pendingSend = null
            Thread {
                if (group || img != null) Mms.send(this, members, t.ifBlank { null }, img, sub)
                else Sms.send(this, address, t, sub)
                if (thread == 0L && address.isNotBlank()) thread = if (group) try { Telephony.Threads.getOrCreateThreadId(this, members.toSet()) } catch (e: Exception) { 0L } else Sms.threadFor(this, address)
                runOnUiThread { load() }
            }.start()
        }
        if (Prefs.undoSend(this)) {
            pendingSend = job; undoText = t; undoImage = img
            undoBar.visibility = View.VISIBLE
            main.postDelayed(job, 3000)
        } else job.run()
    }

    private var undoText = ""
    private var undoImage: Uri? = null
    private fun undo() {
        pendingSend?.let { main.removeCallbacks(it) }
        pendingSend = null; undoBar.visibility = View.GONE
        input.setText(undoText); input.setSelection(undoText.length)
        undoImage?.let { setImage(it) }
    }

    /** Long-press send: pick a time to send later. */
    private fun sendLater() {
        val t = input.text.toString()
        if (t.isBlank() || group) { toast(R.string.later_text_only); return }
        val now = java.util.Calendar.getInstance()
        android.app.DatePickerDialog(this, { _, y, m, d ->
            android.app.TimePickerDialog(this, { _, h, min ->
                val cal = java.util.Calendar.getInstance().apply { set(y, m, d, h, min, 0) }
                if (cal.timeInMillis <= System.currentTimeMillis()) { toast(R.string.pick_future); return@TimePickerDialog }
                Scheduled.add(this, address, t, cal.timeInMillis, subId)
                input.setText(""); clearDraftNow(); renderScheduled(); toast(R.string.scheduled_ok)
            }, now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE), true).show()
        }, now.get(java.util.Calendar.YEAR), now.get(java.util.Calendar.MONTH), now.get(java.util.Calendar.DAY_OF_MONTH)).show()
    }

    private fun renderScheduled() {
        schedBox.removeAllViews()
        if (group) return
        for (it in Scheduled.forThread(this, address)) {
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = round(col(R.color.tonal), 16f, col(R.color.line))
                setPadding(px(14), px(8), px(6), px(8))
            }
            row.addView(icon(R.drawable.ic_history, col(R.color.emerald), 18))
            row.addView(text(getString(R.string.scheduled_for, stampFull(it.at)) + "\n" + it.body, 13f).apply {
                maxLines = 2; setPaddingRelative(px(10), 0, px(6), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            val id = it.id
            row.addView(iconButton(R.drawable.ic_close, 0, col(R.color.sub), 36, 18) { Scheduled.cancel(this, id); renderScheduled() })
            schedBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4) })
        }
    }

    private fun stampFull(t: Long) = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", loc()))

    @Suppress("DEPRECATION")
    private fun pickImage() {
        try { startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 40) } catch (e: Exception) { }
    }

    @Deprecated("Activity result")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 40 && res == RESULT_OK) data?.data?.let { setImage(it) }
    }

    private fun setImage(u: Uri) {
        image = u
        attachBox.removeAllViews(); attachBox.visibility = View.VISIBLE
        val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; background = round(col(R.color.card), 12f, col(R.color.line)) }
        iv.tag = u.toString()
        attachBox.addView(iv, LinearLayout.LayoutParams(px(64), px(64)))
        attachBox.addView(text(getString(R.string.photo_attached), 13f, col(R.color.sub)).apply { setPaddingRelative(px(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        attachBox.addView(iconButton(R.drawable.ic_close, 0, col(R.color.sub), 36, 18) { clearImage() })
        val key = u.toString()
        runBg({ Images.load(applicationContext, u, 200) }) { b ->
            if (b != null && iv.tag == key) iv.setImageBitmap(b)
        }
    }

    private fun clearImage() { image = null; attachBox.removeAllViews(); attachBox.visibility = View.GONE }

    private fun showSnippets() {
        val list = Snippets.list(this)
        val items = mutableListOf<Triple<Int, String, () -> Unit>>()
        for (s in list) {
            items.add(Triple(R.drawable.ic_note, "${s.title} — ${s.body.take(32)}") {
                val cur = input.text.toString()
                val pos = input.selectionStart.coerceIn(0, cur.length)
                val insert = if (pos > 0 && cur[pos - 1] != ' ' && cur[pos - 1] != '\n') " ${s.body}" else s.body
                input.text.insert(pos, insert)
            })
        }
        items.add(Triple(R.drawable.ic_add, getString(R.string.add_snippet)) { addSnippetDialog() })
        if (list.isNotEmpty()) {
            items.add(Triple(R.drawable.ic_delete, getString(R.string.delete)) { manageSnippetsDialog() })
        }
        sheet(getString(R.string.snippets), items)
    }

    private fun addSnippetDialog(existing: Snippets.Snippet? = null) {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val etTitle = EditText(this).apply {
            hint = getString(R.string.snippet_title_hint); typeface = font; textSize = 15.5f
            setTextColor(col(R.color.text)); setHintTextColor(col(R.color.sub)); isSingleLine = true
            background = round(col(R.color.tonal), 14f, col(R.color.line))
            setPadding(px(14), px(11), px(14), px(11))
            if (existing != null) setText(existing.title)
        }
        val etBody = EditText(this).apply {
            hint = getString(R.string.snippet_body_hint); typeface = font; textSize = 15.5f
            setTextColor(col(R.color.text)); setHintTextColor(col(R.color.sub)); minLines = 3
            gravity = Gravity.TOP or Gravity.START
            background = round(col(R.color.tonal), 14f, col(R.color.line))
            setPadding(px(14), px(11), px(14), px(11))
            if (existing != null) setText(existing.body)
        }
        val cardBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(col(R.color.card), 24f, col(R.color.line))
            setPadding(px(22), px(20), px(22), px(18))
            addView(text(getString(R.string.add_snippet), 18f, col(R.color.text), true).apply {
                setPadding(0, 0, 0, px(14))
            })
            addView(etTitle, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })
            addView(etBody, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })
            val actions = LinearLayout(this@ThreadActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
                addView(
                    pillButton(getString(R.string.cancel), PillStyle.OUTLINED) { d.dismiss() },
                    LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) }
                )
                addView(pillButton(getString(R.string.save), PillStyle.PRIMARY) {
                    if (existing == null) Snippets.add(this@ThreadActivity, etTitle.text.toString(), etBody.text.toString())
                    else Snippets.update(this@ThreadActivity, existing.id, etTitle.text.toString(), etBody.text.toString())
                    d.dismiss()
                })
            }
            addView(actions)
        }
        val outer = FrameLayout(this).apply {
            setPadding(px(20), px(16), px(20), px(16))
            addView(cardBox, FrameLayout.LayoutParams(-1, -2))
        }
        d.setContentView(outer)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        d.show()
    }

    private fun manageSnippetsDialog() {
        val list = Snippets.list(this)
        if (list.isEmpty()) { toast(R.string.no_snippets); return }
        val items = list.map { s -> Triple(R.drawable.ic_delete, "${s.title}: ${s.body.take(28)}") { Snippets.delete(this, s.id) } }
        sheet(getString(R.string.snippets), items)
    }

    private fun menu() {
        if (menuLoading) return
        menuLoading = true
        runBg({
            val app = applicationContext
            val info = if (group) null else Names.info(app, address)
            val title = if (group) Sms.groupName(app, members, lookupContacts = true) else info?.name ?: address
            info to title
        }) { (info, title) ->
            menuLoading = false
            val archived = Archive.isArchived(this, thread)
            val locked = ChatVault.isLockedThread(this, thread)
            val blocked = Spam.isSpam(this, thread, address, "")
            sheet(title, listOf(
                Triple(R.drawable.ic_call, getString(R.string.call)) { Sahl.callVia(this, address) },
                Triple(R.drawable.ic_person_add, getString(R.string.add_contact)) {
                    val i = Intent(Intent.ACTION_INSERT).setType(android.provider.ContactsContract.Contacts.CONTENT_TYPE)
                        .putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, address)
                    if (info?.name != null && !info.saved) i.putExtra(android.provider.ContactsContract.Intents.Insert.NAME, info.name)
                    try { packageManager.getPackageInfo("com.sahl.contacts", 0); i.setPackage("com.sahl.contacts") } catch (e: Exception) { }
                    try { startActivity(i) } catch (e: Exception) { }
                },
                Triple(R.drawable.ic_copy, getString(R.string.copy_number)) { copy(address) },
                Triple(R.drawable.ic_star, getString(if (Prefs.pinned(this, thread)) R.string.unpin else R.string.pin)) { Prefs.togglePin(this, thread) },
                Triple(R.drawable.ic_bell, getString(if (Prefs.muted(this, thread)) R.string.unmute else R.string.mute)) { Prefs.toggleMute(this, thread) },
                Triple(R.drawable.ic_visibility_off, getString(if (Prefs.hiddenChat(this, thread)) R.string.show_previews else R.string.hide_previews)) {
                    Prefs.toggleHiddenChat(this, thread); toast(if (Prefs.hiddenChat(this, thread)) R.string.previews_hidden else R.string.previews_shown)
                },
                Triple(R.drawable.ic_history, getString(if (archived) R.string.unarchive else R.string.archive)) {
                    Archive.setArchived(this, listOf(thread), !archived)
                    toast(if (archived) R.string.unarchived_toast else R.string.archived_toast)
                    if (!archived) finish()
                },
                Triple(R.drawable.ic_lock, getString(if (locked) R.string.unlock_chat else R.string.lock_chat)) {
                    ChatVault.setLocked(this, listOf(thread), !locked)
                    toast(if (locked) R.string.unlocked_toast else R.string.locked_toast)
                    if (!locked) finish()
                },
                Triple(R.drawable.ic_block, getString(if (blocked) R.string.unblock else R.string.block_spam)) {
                    if (blocked) {
                        Spam.unblock(this, thread, address)
                        toast(R.string.unblocked_toast)
                    } else {
                        Spam.block(this, thread, address)
                        toast(R.string.blocked_moved_spam)
                        finish()
                    }
                },
                Triple(R.drawable.ic_delete, getString(R.string.delete_chat)) {
                    sahlAlertDialog(
                        title = getString(R.string.delete_chat),
                        message = getString(R.string.delete_chat_q),
                        positiveText = getString(R.string.delete),
                        negativeText = getString(R.string.cancel),
                        dangerPositive = true,
                        onPositive = {
                            ThreadMemoryCache.invalidate(thread)
                            runBg({ Sms.deleteThread(applicationContext, thread) }) { finish() }
                        }
                    )
                }
            ))
        }
    }

    /** Shows the message with selectable text — pick any part and copy it. */
    private fun selectText(body: String) {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val tv = TextView(this).apply {
            text = body; textSize = 16.5f; typeface = font; setTextColor(col(R.color.text)); setTextIsSelectable(true)
            setPadding(px(14), px(12), px(14), px(12)); setLineSpacing(0f, 1.2f)
        }
        val sv = ScrollView(this).apply {
            background = round(col(R.color.tonal), 14f, col(R.color.line))
            addView(tv)
        }
        val cardBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(col(R.color.card), 24f, col(R.color.line))
            setPadding(px(22), px(20), px(22), px(18))
            addView(text(getString(R.string.select_text), 18f, col(R.color.text), true).apply {
                setPadding(0, 0, 0, px(12))
            })
            addView(sv, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })
            val actions = LinearLayout(this@ThreadActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
                addView(
                    pillButton(getString(R.string.cancel), PillStyle.OUTLINED) { d.dismiss() },
                    LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) }
                )
                addView(pillButton(getString(R.string.copy_selected), PillStyle.PRIMARY) {
                    val a = tv.selectionStart; val b = tv.selectionEnd
                    copy(if (a in 0 until b) body.substring(a, b) else body)
                    d.dismiss()
                })
            }
            addView(actions)
        }
        val outer = FrameLayout(this).apply {
            setPadding(px(20), px(16), px(20), px(16))
            addView(cardBox, FrameLayout.LayoutParams(-1, -2))
        }
        d.setContentView(outer)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        d.show()
        // Long-press a word to start selecting; drag the handles to adjust
        tv.post { tv.requestFocus() }
    }

    private fun copy(s: String, sensitive: Boolean = false) {
        if (sensitive) Sms.copySensitive(this, "code", s)
        else getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("text", s))
        toast(R.string.copied)
    }

    private fun msgActions(m: Msg) {
        val key = "s:" + m.id
        val starred = Stars.isStarred(this, key)
        val items = mutableListOf<Triple<Int, String, () -> Unit>>(
            Triple(if (starred) R.drawable.ic_star_border else R.drawable.ic_star, getString(if (starred) R.string.unstar else R.string.star)) {
                Stars.toggle(this, key, thread, address, m.body, m.date); adapter.notifyDataSetChanged()
            },
            Triple(R.drawable.ic_copy, getString(R.string.copy)) { copy(m.body) },
            Triple(R.drawable.ic_edit, getString(R.string.select_text)) { selectText(m.body) },
            Triple(R.drawable.ic_share, getString(R.string.share)) {
                try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, m.body), getString(R.string.share))) } catch (e: Exception) { }
            })
        Sms.otp(m.body)?.let { code -> items.add(0, Triple(R.drawable.ic_lock, getString(R.string.copy_code, code)) { copy(code, sensitive = true) }) }
        if (m.failed) items.add(0, Triple(R.drawable.ic_send, getString(R.string.retry)) {
            Thread { Sms.deleteMessage(this, m.id); Sms.send(this, address, m.body, subId); runOnUiThread { load() } }.start()
        })
        items.add(Triple(R.drawable.ic_delete, getString(R.string.delete)) {
            runBg({ Sms.deleteMessage(applicationContext, m.id) }) { load() }
        })
        sheet(null, items)
    }

    private fun mmsActions(m: MmsMsg) {
        val items = mutableListOf<Triple<Int, String, () -> Unit>>()
        if (m.box == Telephony.Mms.MESSAGE_BOX_FAILED) {
            items.add(Triple(R.drawable.ic_send, getString(R.string.retry)) {
                val imgUri = m.images.firstOrNull()?.let { Uri.parse("content://mms/part/$it") }
                val targets = if (m.addresses.isNotEmpty()) m.addresses else members
                Thread {
                    Mms.delete(applicationContext, m.id)
                    Mms.send(applicationContext, targets, m.text.ifBlank { null }, imgUri, subId)
                    runOnUiThread { load() }
                }.start()
            })
        }
        if (m.text.isNotBlank()) {
            items.add(Triple(R.drawable.ic_copy, getString(R.string.copy)) { copy(m.text) })
            items.add(Triple(R.drawable.ic_edit, getString(R.string.select_text)) { selectText(m.text) })
        }
        items.add(Triple(R.drawable.ic_delete, getString(R.string.delete)) {
            runBg({ Mms.delete(applicationContext, m.id) }) { load() }
        })
        sheet(null, items)
    }

    private fun loc() = resources.configuration.locales[0]
    private fun day(t: Long) = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()
    private fun dayLabel(d: LocalDate): String =
        SahlDates.formatDayPillLabel(
            date = d,
            today = LocalDate.now(),
            todayLabel = getString(R.string.today),
            yesterdayLabel = getString(R.string.yesterday),
            locale = loc()
        )

    private fun updateThreadStickyPill() {
        if (!::list.isInitialized || !::stickyDayPill.isInitialized) return
        if (msgs.isEmpty()) {
            stickyDayPill.visibility = View.GONE
            return
        }
        val threshold = px(38)
        var topPos = list.firstVisiblePosition.coerceIn(0, msgs.lastIndex)
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i) ?: continue
            val pos = list.firstVisiblePosition + i
            if (pos in msgs.indices && child.bottom > threshold) {
                topPos = pos
                break
            }
        }
        val activeDay = day(dateOf(msgs[topPos]))
        stickyDayPill.text = dayLabel(activeDay)
        stickyDayPill.visibility = View.VISIBLE

        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i) ?: continue
            val pos = list.firstVisiblePosition + i
            val sep = when (val tag = child.tag) {
                is SmsHolder -> tag.dateSep
                is MmsHolder -> tag.dateSep
                else -> null
            } ?: continue
            if (sep.visibility == View.VISIBLE && pos in msgs.indices) {
                val overlapsSticky = child.top < px(42) && day(dateOf(msgs[pos])) == activeDay
                sep.alpha = if (overlapsSticky) 0f else 1f
            }
        }
    }

    private fun resolvePendingJumpDay(targetDay: LocalDate) {
        val dayIdx = ThreadCalendarIndex.findFirstPositionForDay(msgs, targetDay) { dateOf(it) }
        val needsMore = ThreadCalendarIndex.needsOlderPageForDay(msgs, targetDay, hasMoreOlder) { dateOf(it) }
        when {
            dayIdx >= 0 && !needsMore -> {
                pendingJumpDay = null
                scrollToBottomOnNextLoad = false
                list.post {
                    list.setSelectionFromTop(dayIdx, px(44))
                    updateThreadStickyPill()
                }
            }
            hasMoreOlder -> {
                scrollToBottomOnNextLoad = false
                loadOlderMessages()
            }
            dayIdx >= 0 -> {
                pendingJumpDay = null
                scrollToBottomOnNextLoad = false
                list.post {
                    list.setSelectionFromTop(dayIdx, px(44))
                    updateThreadStickyPill()
                }
            }
            else -> {
                pendingJumpDay = null
                toast(R.string.thread_calendar_no_messages)
            }
        }
    }

    private fun jumpToThreadDay(targetDay: LocalDate) {
        val dayIdx = ThreadCalendarIndex.findFirstPositionForDay(msgs, targetDay) { dateOf(it) }
        val needsMore = ThreadCalendarIndex.needsOlderPageForDay(msgs, targetDay, hasMoreOlder) { dateOf(it) }
        when {
            dayIdx >= 0 && !needsMore -> {
                pendingJumpDay = null
                scrollToBottomOnNextLoad = false
                list.post {
                    list.setSelectionFromTop(dayIdx, px(44))
                    updateThreadStickyPill()
                }
            }
            hasMoreOlder -> {
                pendingJumpDay = targetDay
                scrollToBottomOnNextLoad = false
                loadOlderMessages()
            }
            dayIdx >= 0 -> {
                pendingJumpDay = null
                scrollToBottomOnNextLoad = false
                list.post {
                    list.setSelectionFromTop(dayIdx, px(44))
                    updateThreadStickyPill()
                }
            }
            else -> {
                pendingJumpDay = null
                toast(R.string.thread_calendar_no_messages)
            }
        }
    }

    private fun openThreadCalendarSheet() {
        val loc = loc()
        val today = LocalDate.now()
        var dayCounts = ThreadCalendarIndex.buildDayCounts(msgs.map { dateOf(it) })
        var selectedDay = ThreadCalendarIndex.latestMessageDay(dayCounts) ?: today
        var month = YearMonth.from(selectedDay)

        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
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
        topBar.addView(text(getString(R.string.thread_calendar_title), 18f, col(R.color.text), true), LinearLayout.LayoutParams(0, -2, 1f))
        val latestBtn = pillButton(getString(R.string.thread_calendar_latest), PillStyle.TONAL, compact = true) { }
        topBar.addView(latestBtn)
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
        val jumpBtn = pillButton(getString(R.string.calendar_jump), PillStyle.PRIMARY, compact = true) {
            d.dismiss()
            jumpToThreadDay(selectedDay)
        }
        actionsRow.addView(jumpBtn)
        selectedBox.addView(selectedDateTv)
        selectedBox.addView(selectedCountTv)
        selectedBox.addView(actionsRow)
        box.addView(selectedBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })

        val monthFmt = DateTimeFormatter.ofPattern("MMMM yyyy", loc)
        lateinit var renderCalendar: () -> Unit

        fun updateSelectedInfo() {
            selectedDateTv.text = dayLabel(selectedDay)
            val cnt = dayCounts[selectedDay] ?: 0
            selectedCountTv.text = if (cnt > 0) {
                resources.getQuantityString(R.plurals.thread_calendar_day_messages, cnt, cnt)
            } else {
                getString(R.string.thread_calendar_no_messages)
            }
            jumpBtn.visibility = if (cnt > 0) View.VISIBLE else View.GONE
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
                        val hasMessages = (dayCounts[cellDate] ?: 0) > 0
                        val isSel = cellDate == selectedDay && hasMessages
                        val isToday = cellDate == today

                        val cell = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER
                            setPadding(0, px(3), 0, px(3))
                            alpha = if (hasMessages) 1f else 0.35f
                            isClickable = hasMessages
                            isEnabled = hasMessages
                            if (hasMessages) {
                                setOnClickListener {
                                    selectedDay = cellDate
                                    renderCalendar()
                                }
                            }
                        }
                        if (hasMessages) cell.press(14f)

                        val numTv = text(
                            if (loc.language == "ar") SahlDates.toArabicDigits(cellDate.dayOfMonth.toString())
                            else cellDate.dayOfMonth.toString(),
                            13.5f,
                            when {
                                isSel -> 0xFFFFFFFF.toInt()
                                hasMessages -> col(R.color.emerald)
                                isToday -> col(R.color.text)
                                else -> col(R.color.sub)
                            },
                            hasMessages
                        ).apply {
                            gravity = Gravity.CENTER
                            background = when {
                                isSel -> oval(col(R.color.emerald))
                                hasMessages -> round(col(R.color.tonal), 14f, col(R.color.day_pill_border))
                                isToday -> round(0, 14f, col(R.color.line))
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
        latestBtn.setOnClickListener {
            val latest = ThreadCalendarIndex.latestMessageDay(dayCounts) ?: today
            selectedDay = latest
            month = YearMonth.from(latest)
            renderCalendar()
        }

        renderCalendar()

        d.setContentView(box)
        applySheetInsets(box)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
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

        val tid = thread
        if (tid != 0L) {
            runBg(
                work = {
                    val zone = ZoneId.systemDefault()
                    val timestamps = ArrayList<Long>()
                    try {
                        contentResolver.query(
                            Telephony.Sms.CONTENT_URI,
                            arrayOf(Telephony.Sms.DATE),
                            "${Telephony.Sms.THREAD_ID}=?",
                            arrayOf(tid.toString()),
                            null
                        )?.use { c ->
                            while (c.moveToNext()) timestamps.add(c.getLong(0))
                        }
                        contentResolver.query(
                            Telephony.Mms.CONTENT_URI,
                            arrayOf("date"),
                            "thread_id=?",
                            arrayOf(tid.toString()),
                            null
                        )?.use { c ->
                            while (c.moveToNext()) timestamps.add(c.getLong(0) * 1000L)
                        }
                    } catch (_: Exception) { }
                    ThreadCalendarIndex.buildDayCounts(timestamps, zone)
                },
                onUi = { updated ->
                    if (d.isShowing && updated.isNotEmpty()) {
                        dayCounts = updated
                        if ((dayCounts[selectedDay] ?: 0) == 0) {
                            ThreadCalendarIndex.latestMessageDay(dayCounts)?.let { latest ->
                                selectedDay = latest
                                month = YearMonth.from(latest)
                            }
                        }
                        renderCalendar()
                    }
                }
            )
        }
    }
    private fun time(t: Long) = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm", loc()))
    private fun simLabel(sub: Int) = if (sims.size > 1 && sub >= 0) sims.firstOrNull { it.subId == sub }?.label else null

    private fun dateOf(o: Any) = if (o is Msg) o.date else (o as MmsMsg).date

    private fun loadMmsImage(uri: Uri, iv: ImageView) {
        val key = uri.toString()
        iv.tag = key
        val cached = mmsImageCache.get(key)
        if (cached != null) {
            iv.setImageBitmap(cached)
            return
        }
        iv.setImageDrawable(null)
        runBg({ Images.load(applicationContext, uri, 700) }) { bmp ->
            if (bmp != null) {
                mmsImageCache.put(key, bmp)
                if (iv.tag == key) iv.setImageBitmap(bmp)
            }
        }
    }

    private class ChipSlot(
        val root: LinearLayout,
        val iconView: ImageView,
        val labelView: TextView,
        var action: (() -> Unit)? = null
    )

    private class WarnChipSlot(
        val root: LinearLayout,
        val labelView: TextView,
        var action: (() -> Unit)? = null
    )

    private class SmsHolder(
        val mine: Boolean,
        val dateSep: TextView,
        val bubble: LinearLayout,
        val bubbleBg: GradientDrawable,
        val bodyView: TextView,
        val metaView: TextView,
        val chipsScroll: HorizontalScrollView?,
        val chipsRow: LinearLayout?,
        val normalChips: MutableList<ChipSlot>,
        val warnChips: MutableList<WarnChipSlot>,
        var boundMsg: Msg? = null
    )

    private class MmsHolder(
        val mine: Boolean,
        val dateSep: TextView,
        val senderView: TextView?,
        val bubble: LinearLayout,
        val bubbleBg: GradientDrawable,
        val imagesBox: LinearLayout,
        val imageViews: MutableList<ImageView>,
        val bodyView: TextView,
        val metaView: TextView,
        var boundMms: MmsMsg? = null
    )

    private inner class Bubbles : BaseAdapter() {
        override fun getCount() = msgs.size
        override fun getItem(p: Int) = msgs[p]
        override fun getItemId(p: Int): Long = when (val item = msgs[p]) {
            is Msg -> item.id
            is MmsMsg -> -item.id - 1L
            else -> p.toLong()
        }
        override fun getViewTypeCount() = 4
        override fun getItemViewType(p: Int): Int = when (val item = msgs[p]) {
            is Msg -> if (item.outgoing) TYPE_SMS_OUT else TYPE_SMS_IN
            is MmsMsg -> if (item.outgoing) TYPE_MMS_OUT else TYPE_MMS_IN
            else -> TYPE_SMS_IN
        }

        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val item = msgs[p]
            val type = getItemViewType(p)
            return if (item is MmsMsg) {
                val mine = type == TYPE_MMS_OUT
                val row = cv ?: createMmsView(mine)
                bindMmsView(row.tag as MmsHolder, p, item)
                row
            } else {
                val mine = type == TYPE_SMS_OUT
                val row = cv ?: createSmsView(mine)
                bindSmsView(row.tag as SmsHolder, p, item as Msg)
                row
            }
        }

        private fun createSmsView(mine: Boolean): View {
            val outer = LinearLayout(this@ThreadActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), px(2), px(12), px(2))
            }
            val dateSep = text("", 12f, col(R.color.emerald), true).apply {
                background = round(col(R.color.day_pill_bg), 16f, col(R.color.day_pill_border))
                setPadding(px(14), px(5), px(14), px(5))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                visibility = View.GONE
            }
            outer.addView(dateSep, LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = px(10)
                bottomMargin = px(6)
            })

            val small = 6f * dp
            val big = 20f * dp
            val ltr = !rtl
            val bubbleBg = GradientDrawable().apply {
                cornerRadii = if (mine == ltr) floatArrayOf(big, big, big, big, small, small, big, big)
                else floatArrayOf(big, big, big, big, big, big, small, small)
            }
            val bodyView = text("", 16f, if (mine) 0xFFFFFFFF.toInt() else col(R.color.text)).apply {
                setTextIsSelectable(false)
            }
            val metaView = text("", 11f, if (mine) 0xCCFFFFFF.toInt() else col(R.color.sub)).apply {
                gravity = Gravity.END; setPadding(0, px(3), 0, 0)
            }
            val bubble = LinearLayout(this@ThreadActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = bubbleBg
                setPadding(px(14), px(9), px(14), px(7))
                addView(bodyView)
                addView(metaView, LinearLayout.LayoutParams(-1, -2))
            }
            val rowAlign = LinearLayout(this@ThreadActivity).apply {
                gravity = if (mine) Gravity.END else Gravity.START
                addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
                    if (mine) marginStart = px(56) else marginEnd = px(56)
                })
            }
            outer.addView(rowAlign, LinearLayout.LayoutParams(-1, -2))

            var chipsScroll: HorizontalScrollView? = null
            var chipsRow: LinearLayout? = null
            if (!mine) {
                chipsRow = LinearLayout(this@ThreadActivity)
                chipsScroll = HorizontalScrollView(this@ThreadActivity).apply {
                    isHorizontalScrollBarEnabled = false
                    visibility = View.GONE
                    addView(chipsRow)
                }
                outer.addView(chipsScroll, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4) })
            }

            val holder = SmsHolder(
                mine = mine,
                dateSep = dateSep,
                bubble = bubble,
                bubbleBg = bubbleBg,
                bodyView = bodyView,
                metaView = metaView,
                chipsScroll = chipsScroll,
                chipsRow = chipsRow,
                normalChips = ArrayList(),
                warnChips = ArrayList()
            )
            bubble.setOnLongClickListener { holder.boundMsg?.let { msgActions(it) }; true }
            bubble.setOnClickListener {
                val bound = holder.boundMsg
                if (bound != null && bound.failed) msgActions(bound)
            }
            outer.tag = holder
            return outer
        }

        private fun bindSmsView(h: SmsHolder, p: Int, m: Msg) {
            h.boundMsg = m
            val showDate = p == 0 || day(dateOf(msgs[p - 1])) != day(m.date)
            if (showDate) {
                h.dateSep.text = dayLabel(day(m.date))
                h.dateSep.alpha = 1f
                h.dateSep.visibility = View.VISIBLE
            } else {
                h.dateSep.visibility = View.GONE
            }

            val mine = h.mine
            val isHi = highlightActive && ((m.id == highlightMsgId) || (matchIndex in matchPositions.indices && matchPositions[matchIndex] == p))
            h.bubbleBg.setColor(if (m.failed) col(R.color.danger) else if (mine) col(R.color.emerald) else col(R.color.card))
            h.bubbleBg.setStroke(if (isHi) px(2) else 0, if (isHi) col(R.color.gold) else 0)

            val fg = if (mine || m.failed) 0xFFFFFFFF.toInt() else col(R.color.text)
            h.bodyView.setTextColor(fg)
            h.bodyView.setLinkTextColor(if (mine || m.failed) 0xFFFFFFFF.toInt() else col(R.color.emerald))
            h.bodyView.autoLinkMask = if (!mine && !isSavedContact) Linkify.PHONE_NUMBERS else (Linkify.WEB_URLS or Linkify.PHONE_NUMBERS or Linkify.EMAIL_ADDRESSES)
            h.bodyView.text = highlightText(m.body)

            val status = when {
                m.failed -> getString(R.string.failed_tap)
                m.pending -> getString(R.string.sending)
                mine && m.delivered -> "✓✓"
                mine -> "✓"
                else -> ""
            }
            val star = if (Stars.isStarred(this@ThreadActivity, "s:" + m.id)) "★ " else ""
            h.metaView.setTextColor(if (mine || m.failed) 0xCCFFFFFF.toInt() else col(R.color.sub))
            h.metaView.text = star + listOfNotNull(time(m.date), simLabel(m.subId), status.ifEmpty { null }).joinToString(" · ")
            h.bubble.isClickable = m.failed

            if (!mine && h.chipsRow != null && h.chipsScroll != null) {
                bindSmartChips(h, m)
            }
        }

        private fun acquireNormalChip(h: SmsHolder, idx: Int): ChipSlot {
            if (idx < h.normalChips.size) return h.normalChips[idx]
            val iv = icon(R.drawable.ic_copy, col(R.color.emerald), 16)
            val tv = text("", 13f, col(R.color.emerald), true).apply { setPaddingRelative(px(6), 0, 0, 0) }
            val slot = ChipSlot(
                root = LinearLayout(this@ThreadActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = round(col(R.color.tonal), 14f, col(R.color.line))
                    setPadding(px(10), px(6), px(12), px(6))
                    addView(iv)
                    addView(tv)
                }.press(14f),
                iconView = iv,
                labelView = tv
            )
            slot.root.setOnClickListener { slot.action?.invoke() }
            h.normalChips.add(slot)
            h.chipsRow?.addView(slot.root, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6) })
            return slot
        }

        private fun acquireWarnChip(h: SmsHolder, idx: Int): WarnChipSlot {
            if (idx < h.warnChips.size) return h.warnChips[idx]
            val tv = text("", 13f, col(R.color.warn_fg), true)
            val slot = WarnChipSlot(
                root = LinearLayout(this@ThreadActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = round(col(R.color.warn_bg), 14f, col(R.color.warn_fg))
                    setPadding(px(10), px(6), px(12), px(6))
                    addView(tv)
                }.press(14f),
                labelView = tv
            )
            slot.root.setOnClickListener { slot.action?.invoke() }
            h.warnChips.add(slot)
            h.chipsRow?.addView(slot.root, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6) })
            return slot
        }

        private fun bindSmartChips(h: SmsHolder, m: Msg) {
            val meta = smartChipCache.get(m.id) ?: SmartChipMeta(
                otp = Sms.otp(m.body),
                whenAt = Assist.when_(m.body, m.date),
                mapsUri = Places.mapsUri(m.body),
                track = Assist.tracking(m.body),
                iban = Assist.iban(m.body),
                ref = Assist.referenceNumber(m.body),
                urls = ScamDetector.extractUrls(m.body).map { it to ScamDetector.extractDomain(it) }
            ).also { smartChipCache.put(m.id, it) }

            var nIdx = 0
            var wIdx = 0
            fun putChip(iconRes: Int, label: String, go: () -> Unit) {
                val slot = acquireNormalChip(h, nIdx++)
                slot.iconView.setImageResource(iconRes)
                slot.labelView.text = label
                slot.action = go
                slot.root.visibility = View.VISIBLE
            }

            meta.otp?.let { code ->
                putChip(R.drawable.ic_copy, getString(R.string.copy_code, code)) { copy(code, sensitive = true) }
            }
            meta.whenAt?.let { at ->
                putChip(R.drawable.ic_bell, getString(R.string.add_calendar)) {
                    val title = (resolvedName ?: address) + " — " + m.body.lineSequence().first().take(40)
                    try { startActivity(Assist.calendarIntent(title, m.body, at)) } catch (_: Exception) { }
                }
            }
            meta.mapsUri?.let { u ->
                putChip(R.drawable.ic_send, getString(R.string.open_maps)) {
                    try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) { }
                }
            }
            meta.track?.let { tr ->
                putChip(R.drawable.ic_send, getString(R.string.track_x, tr.carrier)) {
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(tr.url))) } catch (_: Exception) { }
                }
            }
            meta.iban?.let { ib ->
                putChip(R.drawable.ic_copy, getString(R.string.copy_iban)) { copy(ib) }
            }
            meta.ref?.let { ref ->
                putChip(R.drawable.ic_copy, getString(R.string.copy_ref, ref)) { copy(ref) }
            }
            if (!isSavedContact) {
                for ((rawUrl, domain) in meta.urls) {
                    val slot = acquireWarnChip(h, wIdx++)
                    slot.labelView.text = "⚠ " + getString(R.string.inspect_link_domain, domain)
                    slot.action = { inspectExternalUrl(rawUrl, domain) }
                    slot.root.visibility = View.VISIBLE
                }
            }
            for (i in nIdx until h.normalChips.size) {
                h.normalChips[i].action = null
                h.normalChips[i].root.visibility = View.GONE
            }
            for (i in wIdx until h.warnChips.size) {
                h.warnChips[i].action = null
                h.warnChips[i].root.visibility = View.GONE
            }
            h.chipsScroll?.visibility = if (nIdx + wIdx > 0) View.VISIBLE else View.GONE
        }

        private fun createMmsView(mine: Boolean): View {
            val outer = LinearLayout(this@ThreadActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), px(2), px(12), px(2))
            }
            val dateSep = text("", 12f, col(R.color.emerald), true).apply {
                background = round(col(R.color.day_pill_bg), 16f, col(R.color.day_pill_border))
                setPadding(px(14), px(5), px(14), px(5))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                visibility = View.GONE
            }
            outer.addView(dateSep, LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = px(10)
                bottomMargin = px(6)
            })

            val senderView = if (!mine) {
                text("", 12f, col(R.color.emerald), true).apply {
                    setPaddingRelative(px(8), px(4), 0, px(2))
                    visibility = View.GONE
                }.also { outer.addView(it) }
            } else null

            val bubbleBg = round(if (mine) col(R.color.emerald) else col(R.color.card), 18f)
            val imagesBox = LinearLayout(this@ThreadActivity).apply { orientation = LinearLayout.VERTICAL }
            val bodyView = text("", 16f, if (mine) 0xFFFFFFFF.toInt() else col(R.color.text)).apply {
                setPadding(px(8), px(4), px(8), 0)
                visibility = View.GONE
            }
            val metaView = text("", 11f, if (mine) 0xCCFFFFFF.toInt() else col(R.color.sub)).apply {
                gravity = Gravity.END; setPadding(px(8), px(3), px(8), px(2))
            }
            val bubble = LinearLayout(this@ThreadActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = bubbleBg
                setPadding(px(6), px(6), px(6), px(6))
                addView(imagesBox)
                addView(bodyView)
                addView(metaView, LinearLayout.LayoutParams(-1, -2))
            }
            val rowAlign = LinearLayout(this@ThreadActivity).apply {
                gravity = if (mine) Gravity.END else Gravity.START
                addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
                    if (mine) marginStart = px(56) else marginEnd = px(56)
                })
            }
            outer.addView(rowAlign, LinearLayout.LayoutParams(-1, -2))

            val holder = MmsHolder(
                mine = mine,
                dateSep = dateSep,
                senderView = senderView,
                bubble = bubble,
                bubbleBg = bubbleBg,
                imagesBox = imagesBox,
                imageViews = ArrayList(),
                bodyView = bodyView,
                metaView = metaView
            )
            bubble.setOnLongClickListener { holder.boundMms?.let { mmsActions(it) }; true }
            outer.tag = holder
            return outer
        }

        private fun bindMmsView(h: MmsHolder, p: Int, m: MmsMsg) {
            h.boundMms = m
            val showDate = p == 0 || day(dateOf(msgs[p - 1])) != day(m.date)
            if (showDate) {
                h.dateSep.text = dayLabel(day(m.date))
                h.dateSep.alpha = 1f
                h.dateSep.visibility = View.VISIBLE
            } else {
                h.dateSep.visibility = View.GONE
            }

            val mine = h.mine
            if (h.senderView != null) {
                if (group && !mine && m.from != null) {
                    h.senderView.text = memberNames[m.from] ?: Names.cached(m.from).first ?: m.from
                    h.senderView.visibility = View.VISIBLE
                } else {
                    h.senderView.visibility = View.GONE
                }
            }

            val isHi = highlightActive && ((m.id == highlightMsgId) || (matchIndex in matchPositions.indices && matchPositions[matchIndex] == p))
            h.bubbleBg.setColor(if (mine) col(R.color.emerald) else col(R.color.card))
            h.bubbleBg.setStroke(if (isHi) px(2) else 0, if (isHi) col(R.color.gold) else 0)

            for (i in m.images.indices) {
                val iv = if (i < h.imageViews.size) {
                    h.imageViews[i]
                } else {
                    ImageView(this@ThreadActivity).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        clipToOutline = true
                        background = round(0x22000000, 14f)
                        adjustViewBounds = true
                    }.also { created ->
                        h.imageViews.add(created)
                        h.imagesBox.addView(created, LinearLayout.LayoutParams(px(230), px(230)).apply { bottomMargin = px(4) })
                    }
                }
                val u = Uri.parse("content://mms/part/${m.images[i]}")
                iv.visibility = View.VISIBLE
                iv.setOnClickListener {
                    try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (_: Exception) { }
                }
                loadMmsImage(u, iv)
            }
            for (i in m.images.size until h.imageViews.size) {
                val iv = h.imageViews[i]
                iv.visibility = View.GONE
                iv.tag = null
                iv.setImageDrawable(null)
                iv.setOnClickListener(null)
            }

            if (m.text.isNotBlank()) {
                h.bodyView.setTextColor(if (mine) 0xFFFFFFFF.toInt() else col(R.color.text))
                h.bodyView.setLinkTextColor(if (mine) 0xFFFFFFFF.toInt() else col(R.color.emerald))
                h.bodyView.autoLinkMask = if (!mine && !isSavedContact) Linkify.PHONE_NUMBERS else (Linkify.WEB_URLS or Linkify.PHONE_NUMBERS)
                h.bodyView.text = highlightText(m.text)
                h.bodyView.visibility = View.VISIBLE
            } else {
                h.bodyView.visibility = View.GONE
            }

            val status = when (m.box) {
                Telephony.Mms.MESSAGE_BOX_FAILED -> getString(R.string.failed_tap)
                Telephony.Mms.MESSAGE_BOX_OUTBOX -> getString(R.string.sending)
                else -> ""
            }
            h.metaView.text = listOfNotNull(time(m.date), simLabel(m.subId), status.ifEmpty { null }).joinToString(" · ")
        }
    }

    private fun inspectExternalUrl(rawUrl: String, domain: String) {
        val guardIntent = Intent("com.sahl.tools.ACTION_INSPECT_URL")
            .setPackage("com.sahl.tools")
            .putExtra("url", rawUrl)
            .putExtra("sender", address)
        try {
            startActivity(guardIntent)
        } catch (_: Exception) {
            sahlAlertDialog(
                title = getString(R.string.unknown_link_title),
                message = getString(R.string.unknown_link_body, domain, rawUrl),
                positiveText = getString(R.string.open_anyway),
                negativeText = getString(R.string.cancel),
                dangerPositive = true,
                onPositive = {
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl))) } catch (_: Exception) {}
                }
            )
        }
    }
}
