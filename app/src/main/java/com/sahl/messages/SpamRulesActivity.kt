package com.sahl.messages

import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*

/** Manage custom spam keyword/sender rules and blocked senders. */
class SpamRulesActivity : SahlActivity() {
    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_RULE = 1
        private const val TYPE_BLOCKED = 2
        private const val TYPE_HINT = 3
    }

    private sealed class Entry {
        data class Header(val title: String) : Entry()
        data class Rule(val value: String) : Entry()
        data class Blocked(val key: String) : Entry()
        data class Hint(val text: String) : Entry()
    }

    private lateinit var ruleInput: EditText
    private lateinit var list: ListView
    private lateinit var emptyView: LinearLayout
    private var entries: List<Entry> = emptyList()
    private val adapter = RulesAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col(R.color.bg)) }
        root.addView(header(getString(R.string.spam_rules), true))

        val addCard = card().apply {
            background = round(col(R.color.card), 20f, col(R.color.line))
            elevation = 0f
        }
        val inputRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        ruleInput = EditText(this).apply {
            hint = getString(R.string.spam_rule_hint)
            typeface = font
            textSize = 15f
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.sub))
            background = round(col(R.color.tonal), 14f, col(R.color.line))
            setPadding(px(14), px(10), px(14), px(10))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, _, _ -> addCurrentRule(); true }
        }
        inputRow.addView(ruleInput, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(8) })
        inputRow.addView(pillButton(getString(R.string.add), PillStyle.PRIMARY, compact = true) { addCurrentRule() })
        addCard.addView(inputRow)
        root.addView(addCard, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(6), px(16), px(8)) })

        val body = FrameLayout(this)
        list = ListView(this).apply {
            divider = null
            selector = ColorDrawable(0)
            clipToPadding = false
            setPadding(px(16), px(4), px(16), px(28))
            adapter = this@SpamRulesActivity.adapter
        }
        body.addView(list, FrameLayout.LayoutParams(-1, -1))

        emptyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(px(32), px(24), px(32), px(64))
            val badge = FrameLayout(this@SpamRulesActivity).apply {
                background = oval(col(R.color.tonal))
                addView(ImageView(this@SpamRulesActivity).apply {
                    setImageResource(R.drawable.ic_block)
                    imageTintList = ColorStateList.valueOf(col(R.color.emerald))
                }, FrameLayout.LayoutParams(px(30), px(30), Gravity.CENTER))
            }
            addView(badge, LinearLayout.LayoutParams(px(64), px(64)))
            addView(text(getString(R.string.no_spam_rules), 15f, col(R.color.text), true).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(14), 0, px(4))
            })
            addView(text(getString(R.string.no_blocked_senders), 13.5f, col(R.color.sub)).apply {
                gravity = Gravity.CENTER
            })
        }
        body.addView(emptyView, FrameLayout.LayoutParams(-1, -1))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        render()
    }

    private fun addCurrentRule() {
        val r = ruleInput.text.toString().trim()
        if (r.isNotEmpty()) {
            Spam.addRule(this, r)
            ruleInput.setText("")
            render()
        }
    }

    private fun confirmRemoveRule(rule: String) {
        sahlAlertDialog(
            title = getString(R.string.delete),
            message = rule,
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            dangerPositive = true,
            onPositive = {
                Spam.removeRule(this, rule)
                render()
            }
        )
    }

    private fun confirmUnblock(key: String) {
        sahlAlertDialog(
            title = getString(R.string.unblock),
            message = key,
            positiveText = getString(R.string.unblock),
            negativeText = getString(R.string.cancel),
            onPositive = {
                Spam.unblockSender(this, key)
                toast(R.string.unblocked_toast)
                render()
            }
        )
    }

    private fun render() {
        val rules = Spam.rules(this)
        val blocked = Spam.blockedSenders(this).sorted()
        val allEmpty = rules.isEmpty() && blocked.isEmpty()
        emptyView.visibility = if (allEmpty) View.VISIBLE else View.GONE
        list.visibility = if (allEmpty) View.GONE else View.VISIBLE
        if (allEmpty) {
            entries = emptyList()
            adapter.notifyDataSetChanged()
            return
        }
        val out = ArrayList<Entry>()
        out.add(Entry.Header(getString(R.string.spam_rules)))
        if (rules.isEmpty()) out.add(Entry.Hint(getString(R.string.no_spam_rules)))
        else rules.forEach { out.add(Entry.Rule(it)) }

        out.add(Entry.Header(getString(R.string.blocked_senders_title)))
        if (blocked.isEmpty()) out.add(Entry.Hint(getString(R.string.no_blocked_senders)))
        else blocked.forEach { out.add(Entry.Blocked(it)) }

        entries = out
        adapter.notifyDataSetChanged()
    }

    private class HeaderHolder(val titleView: TextView)
    private class HintHolder(val textView: TextView)
    private class ActionRowHolder(val labelView: TextView, var boundValue: String = "")

    private inner class RulesAdapter : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(i: Int): Any = entries[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 4
        override fun getItemViewType(i: Int): Int = when (entries[i]) {
            is Entry.Header -> TYPE_HEADER
            is Entry.Rule -> TYPE_RULE
            is Entry.Blocked -> TYPE_BLOCKED
            is Entry.Hint -> TYPE_HINT
        }
        override fun isEnabled(i: Int) = false

        override fun getView(i: Int, cv: View?, parent: ViewGroup): View {
            return when (val entry = entries[i]) {
                is Entry.Header -> {
                    val v: View
                    val h: HeaderHolder
                    if (cv == null) {
                        val tv = label("").apply { setPaddingRelative(px(4), px(12), px(4), px(6)) }
                        h = HeaderHolder(tv)
                        v = tv
                        v.tag = h
                    } else {
                        v = cv
                        h = cv.tag as HeaderHolder
                    }
                    h.titleView.text = entry.title
                    v
                }
                is Entry.Hint -> {
                    val v: View
                    val h: HintHolder
                    if (cv == null) {
                        val tv = text("", 13.5f, col(R.color.sub)).apply {
                            setPadding(px(14), px(12), px(14), px(12))
                            background = round(col(R.color.tonal), 16f, col(R.color.line))
                        }
                        h = HintHolder(tv)
                        v = FrameLayout(this@SpamRulesActivity).apply {
                            setPadding(0, px(2), 0, px(6))
                            addView(tv, FrameLayout.LayoutParams(-1, -2))
                        }
                        v.tag = h
                    } else {
                        v = cv
                        h = cv.tag as HintHolder
                    }
                    h.textView.text = entry.text
                    v
                }
                is Entry.Rule -> {
                    val v: View
                    val h: ActionRowHolder
                    if (cv == null) {
                        val tv = text("", 15f, col(R.color.text)).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        h = ActionRowHolder(tv)
                        val row = LinearLayout(this@SpamRulesActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = round(col(R.color.card), 18f, col(R.color.line))
                            setPadding(px(14), px(10), px(12), px(10))
                            addView(tv, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(10) })
                            addView(pillButton(getString(R.string.delete), PillStyle.TONAL, compact = true, danger = true) {
                                if (h.boundValue.isNotEmpty()) confirmRemoveRule(h.boundValue)
                            })
                        }
                        v = FrameLayout(this@SpamRulesActivity).apply {
                            setPadding(0, px(4), 0, px(4))
                            addView(row, FrameLayout.LayoutParams(-1, -2))
                        }
                        v.tag = h
                    } else {
                        v = cv
                        h = cv.tag as ActionRowHolder
                    }
                    h.boundValue = entry.value
                    h.labelView.text = entry.value
                    v
                }
                is Entry.Blocked -> {
                    val v: View
                    val h: ActionRowHolder
                    if (cv == null) {
                        val tv = text("", 15f, col(R.color.text)).apply {
                            textDirection = View.TEXT_DIRECTION_LTR
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        h = ActionRowHolder(tv)
                        val row = LinearLayout(this@SpamRulesActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = round(col(R.color.card), 18f, col(R.color.line))
                            setPadding(px(14), px(10), px(12), px(10))
                            addView(tv, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(10) })
                            addView(pillButton(getString(R.string.unblock), PillStyle.TONAL, compact = true) {
                                if (h.boundValue.isNotEmpty()) confirmUnblock(h.boundValue)
                            })
                        }
                        v = FrameLayout(this@SpamRulesActivity).apply {
                            setPadding(0, px(4), 0, px(4))
                            addView(row, FrameLayout.LayoutParams(-1, -2))
                        }
                        v.tag = h
                    } else {
                        v = cv
                        h = cv.tag as ActionRowHolder
                    }
                    h.boundValue = entry.key
                    h.labelView.text = entry.key
                    v
                }
            }
        }
    }
}
