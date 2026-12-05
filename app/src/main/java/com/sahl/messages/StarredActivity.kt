package com.sahl.messages

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** All starred messages in one place. */
class StarredActivity : SahlActivity() {
    private data class RowItem(val star: Stars.Star, val displayName: String, val dateText: String)

    private lateinit var list: ListView
    private lateinit var emptyView: LinearLayout
    private var rows: List<RowItem> = emptyList()
    private val adapter = StarAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col(R.color.bg)) }
        root.addView(header(getString(R.string.starred), true))

        val body = FrameLayout(this)
        list = ListView(this).apply {
            divider = null
            selector = ColorDrawable(0)
            clipToPadding = false
            setPadding(px(14), px(4), px(14), px(28))
            adapter = this@StarredActivity.adapter
        }
        body.addView(list, FrameLayout.LayoutParams(-1, -1))

        emptyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(px(32), px(24), px(32), px(64))
            val badge = FrameLayout(this@StarredActivity).apply {
                background = oval(col(R.color.tonal))
                addView(ImageView(this@StarredActivity).apply {
                    setImageResource(R.drawable.ic_star_border)
                    imageTintList = ColorStateList.valueOf(col(R.color.emerald))
                }, FrameLayout.LayoutParams(px(30), px(30), Gravity.CENTER))
            }
            addView(badge, LinearLayout.LayoutParams(px(64), px(64)))
            addView(text(getString(R.string.no_starred), 15f, col(R.color.sub)).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(14), 0, 0)
            })
        }
        body.addView(emptyView, FrameLayout.LayoutParams(-1, -1))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    private fun build() {
        val locale = resources.configuration.locales[0]
        runBg({
            val app = applicationContext
            val stars = Stars.list(app)
            val fmt = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", locale)
            stars.map { s ->
                val name = Names.of(app, s.address.substringBefore(',')).first ?: s.address
                val dateText = Instant.ofEpochMilli(s.date).atZone(ZoneId.systemDefault()).format(fmt)
                RowItem(s, name, dateText)
            }
        }) { loaded ->
            rows = loaded
            adapter.notifyDataSetChanged()
            val empty = rows.isEmpty()
            emptyView.visibility = if (empty) View.VISIBLE else View.GONE
            list.visibility = if (empty) View.GONE else View.VISIBLE
        }
    }

    private fun openThread(s: Stars.Star) {
        startActivity(
            Intent(this, ThreadActivity::class.java)
                .putExtra("thread", s.thread)
                .putExtra("address", s.address)
        )
    }

    private fun copyBody(body: String) {
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("text", body))
        toast(R.string.copied)
    }

    private fun confirmUnstar(s: Stars.Star) {
        val ar = resources.configuration.locales[0].language == "ar"
        sahlAlertDialog(
            title = getString(R.string.unstar),
            message = if (ar) "إزالة هذه الرسالة من المفضلة؟" else "Remove this message from starred?",
            positiveText = getString(R.string.unstar),
            negativeText = getString(R.string.cancel),
            dangerPositive = true,
            onPositive = {
                Stars.toggle(this, s.key, s.thread, s.address, s.body, s.date)
                build()
            }
        )
    }

    private class StarHolder(
        val nameView: TextView,
        val dateView: TextView,
        val bodyView: TextView,
        var bound: Stars.Star? = null
    )

    private inner class StarAdapter : BaseAdapter() {
        private val openLabel by lazy {
            if (resources.configuration.locales[0].language == "ar") "فتح" else "Open"
        }

        override fun getCount() = rows.size
        override fun getItem(i: Int): Any = rows[i]
        override fun getItemId(i: Int) = rows[i].star.key.hashCode().toLong()

        override fun getView(i: Int, cv: View?, parent: ViewGroup): View {
            val wrapper: View
            val h: StarHolder
            if (cv == null) {
                val nameView = text("", 14f, col(R.color.emerald), true).apply {
                    setPaddingRelative(px(6), 0, px(8), 0)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val dateView = text("", 12f, col(R.color.sub))
                val top = LinearLayout(this@StarredActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(icon(R.drawable.ic_star, col(R.color.gold), 16))
                    addView(nameView, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(dateView)
                }
                val bodyView = text("", 15f, col(R.color.text)).apply {
                    setPadding(0, px(8), 0, px(12))
                    setLineSpacing(0f, 1.15f)
                    setTextIsSelectable(false)
                }

                h = StarHolder(nameView, dateView, bodyView)

                val actions = LinearLayout(this@StarredActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                    addView(
                        pillButton(getString(R.string.copy), PillStyle.TONAL, compact = true) {
                            h.bound?.let { copyBody(it.body) }
                        }
                    )
                    addView(
                        pillButton(getString(R.string.unstar), PillStyle.TONAL, compact = true, danger = true) {
                            h.bound?.let { confirmUnstar(it) }
                        },
                        LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(6) }
                    )
                    addView(
                        pillButton(openLabel, PillStyle.TONAL, compact = true) {
                            h.bound?.let { openThread(it) }
                        },
                        LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(6) }
                    )
                }

                val c = card().apply {
                    background = round(col(R.color.card), 20f, col(R.color.line))
                    elevation = 0f
                    addView(top)
                    addView(bodyView)
                    addView(actions)
                    setOnClickListener { h.bound?.let { openThread(it) } }
                }.press(20f)

                wrapper = FrameLayout(this@StarredActivity).apply {
                    setPadding(0, px(5), 0, px(5))
                    addView(c, FrameLayout.LayoutParams(-1, -2))
                }
                wrapper.tag = h
            } else {
                wrapper = cv
                h = cv.tag as StarHolder
            }

            val item = rows[i]
            h.bound = item.star
            h.nameView.text = item.displayName
            h.dateView.text = item.dateText
            h.bodyView.text = item.star.body
            return wrapper
        }
    }
}
