package com.sahl.messages

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Place a call through Sahl Phone (Sahl Union), or the normal dialer. */
fun Sahl.callVia(a: android.app.Activity, number: String) {
    val i = try { a.packageManager.getPackageInfo("com.sahl.phone", 0)
        Intent("com.sahl.phone.action.CALL").setPackage("com.sahl.phone").putExtra("number", number)
    } catch (e: Exception) { Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))) }
    try { a.startActivity(i) } catch (e: Exception) { }
}

/** New message: pick a contact or type a number. Also opens for sms:/smsto: links and shares from other apps. */
class ComposeActivity : SahlActivity() {
    private data class P(val name: String, val number: String, val key: String, val digits: String, val photo: String?, val direct: Boolean = false)

    private var people: List<P> = emptyList()
    private var shown: List<P> = emptyList()
    private lateinit var list: ListView
    private lateinit var emptyView: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var sendPill: TextView
    private lateinit var inputEt: EditText
    private val adapter = PeopleAdapter()
    private var shared: String? = null
    private var opening = false
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // sms:/smsto: links go straight to the conversation
        val d = intent.data
        shared = intent.getStringExtra("sms_body") ?: intent.getStringExtra(Intent.EXTRA_TEXT)
        if (d != null && (d.scheme == "sms" || d.scheme == "smsto" || d.scheme == "mms" || d.scheme == "mmsto")) {
            val to = Uri.decode(d.schemeSpecificPart ?: "")?.substringBefore('?')?.split(',', ';')?.firstOrNull()?.trim()
            if (!to.isNullOrBlank()) { open(to); return }
        }

        val ar = resources.configuration.locales[0].language == "ar"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col(R.color.bg)) }
        root.addView(header(getString(R.string.new_message), true, large = false))

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(4), px(16), px(8))
        }
        val (box, et) = searchBox(getString(R.string.to_hint)) { q -> filter(q) }
        box.background = round(col(R.color.tonal), 24f, col(R.color.line))
        inputEt = et
        et.inputType = android.text.InputType.TYPE_CLASS_TEXT
        et.setOnEditorActionListener { _, _, _ ->
            val t = et.text.toString().trim()
            if (Norm.digits(t).length >= 3) open(t)
            true
        }
        inputRow.addView(box, LinearLayout.LayoutParams(0, -2, 1f))

        sendPill = pillButton(if (ar) "فتح" else "Start", PillStyle.PRIMARY, compact = true) {
            val t = inputEt.text.toString().trim()
            if (Norm.digits(t).length >= 3) open(t)
        }.apply { visibility = View.GONE }
        inputRow.addView(sendPill, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
        root.addView(inputRow)

        val body = FrameLayout(this)
        list = ListView(this).apply {
            divider = null
            selector = ColorDrawable(0)
            clipToPadding = false
            setPadding(0, px(2), 0, px(24))
            adapter = this@ComposeActivity.adapter
        }
        body.addView(list, FrameLayout.LayoutParams(-1, -1))

        emptyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(px(32), px(24), px(32), px(48))
            val badge = FrameLayout(this@ComposeActivity).apply {
                background = oval(col(R.color.tonal))
                addView(ImageView(this@ComposeActivity).apply {
                    setImageResource(R.drawable.ic_person_add)
                    imageTintList = ColorStateList.valueOf(col(R.color.emerald))
                }, FrameLayout.LayoutParams(px(28), px(28), Gravity.CENTER))
            }
            addView(badge, LinearLayout.LayoutParams(px(64), px(64)))
            emptyText = text(getString(R.string.to_hint), 15f, col(R.color.sub)).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(14), 0, 0)
            }
            addView(emptyText)
        }
        body.addView(emptyView, FrameLayout.LayoutParams(-1, -1))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
        if (android.os.Build.VERSION.SDK_INT < 30) {
            @Suppress("DEPRECATION")
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        et.requestFocus()

        runBg({
            val out = ArrayList<P>()
            try {
                contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.PHOTO_THUMBNAIL_URI), null, null, null)?.use {
                    val seen = HashSet<String>()
                    while (it.moveToNext()) {
                        val n = it.getString(1) ?: continue
                        val name = it.getString(0) ?: n
                        if (seen.add(name + Norm.phoneKey(n))) out.add(P(name, n, Norm.text(name), Norm.digits(n), it.getString(2)))
                    }
                }
            } catch (_: Exception) { }
            out.sortBy { it.key }
            out
        }) { out ->
            loaded = true
            people = out
            filter(inputEt.text.toString())
        }
    }

    private fun filter(q: String) {
        val trimmed = q.trim()
        val words = Norm.text(trimmed).split(' ').filter { it.isNotBlank() }
        val dq = Norm.digits(trimmed)
        sendPill.visibility = if (dq.length >= 3) View.VISIBLE else View.GONE

        val l = people.filter { p ->
            words.isEmpty() || words.all { p.key.contains(it) } || (dq.length >= 3 && p.digits.contains(dq))
        }.toMutableList()
        if (dq.length >= 3 && l.none { Norm.phoneKey(it.number) == Norm.phoneKey(trimmed) }) {
            l.add(0, P(getString(R.string.send_to, trimmed), trimmed, "", dq, null, direct = true))
        }
        shown = l
        adapter.notifyDataSetChanged()

        val showEmpty = loaded && shown.isEmpty()
        emptyView.visibility = if (showEmpty) View.VISIBLE else View.GONE
        list.visibility = if (showEmpty) View.GONE else View.VISIBLE
        if (showEmpty) {
            val ar = resources.configuration.locales[0].language == "ar"
            emptyText.text = if (trimmed.isNotEmpty()) {
                if (ar) "لا توجد جهات اتصال مطابقة. أدخل رقماً لبدء محادثة." else "No matching contacts. Type a number to start chatting."
            } else {
                if (ar) "اكتب اسماً أو رقماً لبدء محادثة جديدة." else "Type a name or number to start a new conversation."
            }
        }
    }

    private fun open(number: String) {
        if (opening) return
        opening = true
        val target = number.trim()
        runBg({
            val app = applicationContext
            val tid = Sms.existingThreadFor(app, target)
            Names.info(app, target) // warm cache off main thread
            tid
        }) { tid ->
            startActivity(Intent(this, ThreadActivity::class.java)
                .putExtra("address", target)
                .putExtra("thread", tid)
                .apply { shared?.let { putExtra("body", it) } })
            finish()
        }
    }

    private class PersonHolder(
        val avatarBg: GradientDrawable,
        val avatarIv: ImageView,
        val avatarLetter: TextView,
        val nameView: TextView,
        val numberView: TextView,
        val directPill: TextView,
        var boundNumber: String = ""
    )

    private inner class PeopleAdapter : BaseAdapter() {
        private val directLabel by lazy {
            if (resources.configuration.locales[0].language == "ar") "جديد" else "New"
        }

        override fun getCount() = shown.size
        override fun getItem(i: Int): Any = shown[i]
        override fun getItemId(i: Int) = i.toLong()

        override fun getView(i: Int, cv: View?, parent: ViewGroup): View {
            val row: View
            val h: PersonHolder
            if (cv == null) {
                val avatarBg = oval(col(R.color.emerald))
                val (f, iv, letter) = avatar(44)
                f.background = avatarBg
                val nameView = text("", 16f, col(R.color.text), true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val numberView = text("", 13f, col(R.color.sub)).apply {
                    textDirection = View.TEXT_DIRECTION_LTR
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    maxLines = 1
                }
                val textCol = LinearLayout(this@ComposeActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPaddingRelative(px(14), 0, px(8), 0)
                    addView(nameView)
                    addView(numberView)
                }
                val directPill = text(directLabel, 12f, col(R.color.emerald), true).apply {
                    background = round(col(R.color.tonal), 12f, col(R.color.line))
                    setPadding(px(10), px(4), px(10), px(4))
                    visibility = View.GONE
                }
                h = PersonHolder(avatarBg, iv, letter, nameView, numberView, directPill)
                row = LinearLayout(this@ComposeActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPaddingRelative(px(18), px(10), px(18), px(10))
                    addView(f)
                    addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(directPill)
                    setOnClickListener { if (h.boundNumber.isNotBlank()) open(h.boundNumber) }
                }.press(0f)
                row.tag = h
            } else {
                row = cv
                h = cv.tag as PersonHolder
            }

            val p = shown[i]
            h.boundNumber = p.number
            h.avatarBg.setColor(if (p.direct) col(R.color.emerald) else avatarColor(p.name))
            h.avatarLetter.text = if (p.direct) "+" else Norm.section(p.name).let { if (it == "#") "+" else it }
            Thumbs.load(this@ComposeActivity, p.photo, h.avatarIv, h.avatarLetter)
            h.nameView.text = p.name
            h.numberView.text = p.number
            h.directPill.visibility = if (p.direct) View.VISIBLE else View.GONE
            return row
        }
    }
}
