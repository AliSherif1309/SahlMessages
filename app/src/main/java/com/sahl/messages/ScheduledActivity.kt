package com.sahl.messages

import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar

/** Central manager for all upcoming scheduled messages: view, edit, reschedule, or cancel. */
class ScheduledActivity : SahlActivity() {
    private data class RowItem(val item: Scheduled.Item, val displayName: String, val whenText: String)

    private lateinit var list: ListView
    private lateinit var emptyView: LinearLayout
    private var rows: List<RowItem> = emptyList()
    private val adapter = ScheduledAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col(R.color.bg)) }
        root.addView(header(getString(R.string.scheduled_messages), true))

        val body = FrameLayout(this)
        list = ListView(this).apply {
            divider = null
            selector = ColorDrawable(0)
            clipToPadding = false
            setPadding(px(14), px(4), px(14), px(28))
            adapter = this@ScheduledActivity.adapter
        }
        body.addView(list, FrameLayout.LayoutParams(-1, -1))

        emptyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(px(32), px(24), px(32), px(64))
            val badge = FrameLayout(this@ScheduledActivity).apply {
                background = oval(col(R.color.tonal))
                addView(ImageView(this@ScheduledActivity).apply {
                    setImageResource(R.drawable.ic_history)
                    imageTintList = ColorStateList.valueOf(col(R.color.emerald))
                }, FrameLayout.LayoutParams(px(30), px(30), Gravity.CENTER))
            }
            addView(badge, LinearLayout.LayoutParams(px(64), px(64)))
            addView(text(getString(R.string.no_scheduled), 15f, col(R.color.sub)).apply {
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
            val items = Scheduled.all(app).sortedBy { it.at }
            val fmt = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", locale)
            items.map { item ->
                val name = Names.of(app, item.address).first ?: item.address
                val whenText = Instant.ofEpochMilli(item.at).atZone(ZoneId.systemDefault()).format(fmt)
                RowItem(item, name, whenText)
            }
        }) { loaded ->
            rows = loaded
            adapter.notifyDataSetChanged()
            val empty = rows.isEmpty()
            emptyView.visibility = if (empty) View.VISIBLE else View.GONE
            list.visibility = if (empty) View.GONE else View.VISIBLE
        }
    }

    private fun editItem(item: Scheduled.Item) {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val et = EditText(this).apply {
            setText(item.body)
            setSelection(item.body.length)
            typeface = font
            textSize = 15.5f
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.sub))
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            background = round(col(R.color.tonal), 14f, col(R.color.line))
            setPadding(px(14), px(12), px(14), px(12))
        }
        val cardBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(col(R.color.card), 24f, col(R.color.line))
            setPadding(px(22), px(20), px(22), px(18))
            addView(text(getString(R.string.edit), 18f, col(R.color.text), true).apply {
                setPadding(0, 0, 0, px(12))
            })
            addView(et, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })
            val actions = LinearLayout(this@ScheduledActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                addView(
                    pillButton(getString(R.string.cancel), PillStyle.OUTLINED) { d.dismiss() },
                    LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) }
                )
                addView(pillButton(getString(R.string.save), PillStyle.PRIMARY) {
                    val txt = et.text.toString().trim()
                    if (txt.isNotEmpty()) {
                        Scheduled.update(this@ScheduledActivity, item.id, txt, item.at)
                        build()
                    }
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

    private fun confirmCancel(item: Scheduled.Item) {
        val ar = resources.configuration.locales[0].language == "ar"
        sahlAlertDialog(
            title = getString(R.string.cancel),
            message = if (ar) "إلغاء هذه الرسالة المجدولة؟" else "Cancel this scheduled message?",
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            dangerPositive = true,
            onPositive = {
                Scheduled.cancel(this, item.id)
                build()
            }
        )
    }

    private fun rescheduleItem(item: Scheduled.Item) {
        val cal = Calendar.getInstance().apply { timeInMillis = maxOf(item.at, System.currentTimeMillis()) }
        DatePickerDialog(this, { _, y, m, d ->
            TimePickerDialog(this, { _, h, min ->
                val target = Calendar.getInstance().apply { set(y, m, d, h, min, 0) }
                if (target.timeInMillis <= System.currentTimeMillis()) {
                    toast(R.string.pick_future)
                    return@TimePickerDialog
                }
                Scheduled.update(this, item.id, item.body, target.timeInMillis)
                toast(R.string.scheduled_ok)
                build()
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    private class ScheduledHolder(
        val nameView: TextView,
        val whenView: TextView,
        val bodyView: TextView,
        var bound: Scheduled.Item? = null
    )

    private inner class ScheduledAdapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(i: Int): Any = rows[i]
        override fun getItemId(i: Int) = rows[i].item.id

        override fun getView(i: Int, cv: View?, parent: ViewGroup): View {
            val wrapper: View
            val h: ScheduledHolder
            if (cv == null) {
                val nameView = text("", 15f, col(R.color.text), true).apply {
                    setPaddingRelative(px(8), 0, px(8), 0)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val whenView = text("", 12f, col(R.color.emerald), true)
                val top = LinearLayout(this@ScheduledActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(icon(R.drawable.ic_history, col(R.color.emerald), 16))
                    addView(nameView, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(whenView)
                }
                val bodyView = text("", 15f, col(R.color.text)).apply {
                    setPadding(0, px(8), 0, px(12))
                    setLineSpacing(0f, 1.15f)
                }

                h = ScheduledHolder(nameView, whenView, bodyView)

                val actions = LinearLayout(this@ScheduledActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                    addView(
                        pillButton(getString(R.string.edit), PillStyle.TONAL, compact = true) {
                            h.bound?.let { editItem(it) }
                        }
                    )
                    addView(
                        pillButton(getString(R.string.reschedule), PillStyle.TONAL, compact = true) {
                            h.bound?.let { rescheduleItem(it) }
                        },
                        LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(6) }
                    )
                    addView(
                        pillButton(getString(R.string.cancel), PillStyle.TONAL, compact = true, danger = true) {
                            h.bound?.let { confirmCancel(it) }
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
                }
                wrapper = FrameLayout(this@ScheduledActivity).apply {
                    setPadding(0, px(5), 0, px(5))
                    addView(c, FrameLayout.LayoutParams(-1, -2))
                }
                wrapper.tag = h
            } else {
                wrapper = cv
                h = cv.tag as ScheduledHolder
            }

            val row = rows[i]
            h.bound = row.item
            h.nameView.text = row.displayName
            h.whenView.text = row.whenText
            h.bodyView.text = row.item.body
            return wrapper
        }
    }
}
