package com.example.service

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the edit menu needs to show one system control. */
class ToolRowSpec(val id: String, val label: String, val iconRes: Int, val color: Int)

/**
 * The "+" edit menu of the Side Deck:
 *  - system controls: show / hide and re-arrange,
 *  - your apps: remove and re-arrange,
 *  - document folders for the media viewer,
 *  - add more apps.
 * Re-arranging works by holding a row, then moving it up or down.
 */
class SideDeckEditMenu(
    private val context: Context,
    private val handler: Handler,
    pinnedStart: List<String>,
    private val excludePackage: String,
    private val toolSpecs: Map<String, ToolRowSpec>,
    toolOrderStart: List<String>,
    hiddenStart: Set<String>,
    foldersStart: List<SideDeckFolder>,
    private val onChanged: (List<String>) -> Unit,
    private val onToolsChanged: (List<String>, Set<String>) -> Unit,
    private val onAddFolder: () -> Unit,
    private val onRemoveFolder: (String) -> Unit,
    private val onDone: (List<String>) -> Unit
) {
    private class AppEntry(val pkg: String, val label: String, val icon: Drawable?)

    private class ReorderGroup(val items: MutableList<String>, val onCommit: () -> Unit) {
        var rows: List<View> = emptyList()
    }

    private val density = context.resources.displayMetrics.density
    private val pm = context.packageManager
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val rowHeight = (52 * density).toInt()
    private val rowGap = (6 * density).toInt()

    private val pinned = pinnedStart.toMutableList()
    private val toolOrder = toolOrderStart.filter { toolSpecs.containsKey(it) }.toMutableList()
    private val hidden = hiddenStart.toMutableSet()
    private val folders = foldersStart.toMutableList()
    private var allApps: List<AppEntry> = emptyList()
    private val byPkg = HashMap<String, AppEntry>()

    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    val view: FrameLayout = FrameLayout(context).apply {
        setBackgroundColor(Color.parseColor("#AA000000"))
        isClickable = true
        setOnClickListener { onDone(pinned.toList()) }
    }

    init {
        val screen = context.resources.displayMetrics
        val cardW = minOf(screen.widthPixels - (32 * density).toInt(), (340 * density).toInt())
        val cardH = (screen.heightPixels * 0.80f).toInt()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = sdRoundedBg(Color.parseColor("#F21A1A28"), 26 * density)
            elevation = 24 * density
            isClickable = true // swallow taps so the scrim does not close the menu
            setPadding((14 * density).toInt(), (14 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "Edit Side Deck"
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "Done"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = sdRoundedBg(Color.parseColor("#4F46E5"), 18 * density)
            setPadding((16 * density).toInt(), (8 * density).toInt(), (16 * density).toInt(), (8 * density).toInt())
            setOnClickListener { onDone(pinned.toList()) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(header)
        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = (8 * density).toInt()
        })

        view.addView(card, FrameLayout.LayoutParams(cardW, cardH, Gravity.CENTER))

        render()
        Thread {
            val launcher = android.content.Intent(android.content.Intent.ACTION_MAIN, null)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            val apps = try {
                pm.queryIntentActivities(launcher, 0)
                    .map { ri -> AppEntry(ri.activityInfo.packageName, ri.loadLabel(pm).toString(), try { ri.loadIcon(pm) } catch (_: Exception) { null }) }
                    .filter { it.pkg != excludePackage }
                    .distinctBy { it.pkg }
                    .sortedBy { it.label.lowercase() }
            } catch (_: Exception) {
                emptyList()
            }
            handler.post {
                allApps = apps
                apps.forEach { byPkg[it.pkg] = it }
                render()
            }
        }.start()
    }

    private fun sectionTitle(text: String, hint: String? = null): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (12 * density).toInt(), 0, (6 * density).toInt())
            addView(TextView(context).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
            if (hint != null) addView(TextView(context).apply {
                this.text = hint
                setTextColor(Color.parseColor("#99FFFFFF"))
                textSize = 11f
            })
        }

    private fun iconView(pkg: String, entry: AppEntry?): ImageView =
        ImageView(context).apply {
            val d = entry?.icon ?: try { pm.getApplicationIcon(pkg) } catch (_: Exception) { null }
            if (d != null) setImageDrawable(d) else setImageResource(android.R.drawable.sym_def_app_icon)
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, 9 * density)
                }
            }
            clipToOutline = true
        }

    private fun labelOf(pkg: String): String =
        byPkg[pkg]?.label ?: try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) {
            pkg.substringAfterLast('.')
        }

    private fun roundButton(text: String, bg: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(bg)) }
            setOnClickListener { onClick() }
        }

    private fun baseRow(): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = sdRoundedBg(Color.parseColor("#1FFFFFFF"), 14 * density)
            setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight).apply {
                bottomMargin = rowGap
            }
        }

    private fun handleView(): TextView = TextView(context).apply {
        text = "\u2261"
        setTextColor(Color.parseColor("#99FFFFFF"))
        textSize = 20f
        gravity = Gravity.CENTER
    }

    private fun nameView(text: String): TextView = TextView(context).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 13f
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding((10 * density).toInt(), 0, (6 * density).toInt(), 0)
    }

    private fun render() {
        list.removeAllViews()

        // ---------- system controls ----------
        list.addView(sectionTitle("System controls", "Hold & move to re-arrange \u00B7 switch to show or hide"))
        val toolGroup = ReorderGroup(toolOrder) { onToolsChanged(toolOrder.toList(), hidden.toSet()) }
        val toolRows = ArrayList<View>()
        toolOrder.forEachIndexed { index, id ->
            val spec = toolSpecs[id] ?: return@forEachIndexed
            val row = baseRow()
            row.addView(handleView(), LinearLayout.LayoutParams((26 * density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(ImageView(context).apply {
                setImageResource(spec.iconRes)
                val pad = (7 * density).toInt()
                setPadding(pad, pad, pad, pad)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(spec.color) }
            }, LinearLayout.LayoutParams((34 * density).toInt(), (34 * density).toInt()))
            row.addView(nameView(spec.label), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Switch(context).apply {
                isChecked = id !in hidden
                setOnCheckedChangeListener { _, on ->
                    if (on) hidden.remove(id) else hidden.add(id)
                    onToolsChanged(toolOrder.toList(), hidden.toSet())
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            row.setOnTouchListener(ReorderTouch(toolGroup, index))
            list.addView(row)
            toolRows.add(row)
        }
        toolGroup.rows = toolRows

        // ---------- your apps ----------
        list.addView(sectionTitle("Your apps", "Hold an app, then move it up or down to re-arrange"))
        val appGroup = ReorderGroup(pinned) { onChanged(pinned.toList()) }
        val appRows = ArrayList<View>()
        if (pinned.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "No apps pinned yet. The deck shows automatic apps until you add some below."
                setTextColor(Color.parseColor("#B8FFFFFF"))
                textSize = 11f
                setPadding(0, 0, 0, (8 * density).toInt())
            })
        }
        pinned.forEachIndexed { index, pkg ->
            val row = baseRow()
            row.addView(handleView(), LinearLayout.LayoutParams((26 * density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(iconView(pkg, byPkg[pkg]), LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt()))
            row.addView(nameView(labelOf(pkg)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(roundButton("\u2715", "#B91C1C") {
                pinned.remove(pkg)
                onChanged(pinned.toList())
                render()
            }, LinearLayout.LayoutParams((30 * density).toInt(), (30 * density).toInt()))
            row.setOnTouchListener(ReorderTouch(appGroup, index))
            list.addView(row)
            appRows.add(row)
        }
        appGroup.rows = appRows

        // ---------- document folders ----------
        list.addView(sectionTitle("Document folders", "Shown in the Documents tab of the media viewer"))
        folders.forEach { f ->
            val row = baseRow()
            row.addView(TextView(context).apply {
                text = "\uD83D\uDCC1"
                textSize = 20f
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams((34 * density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(nameView(f.name), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(roundButton("\u2715", "#B91C1C") {
                folders.remove(f)
                onRemoveFolder(f.uri)
                render()
            }, LinearLayout.LayoutParams((30 * density).toInt(), (30 * density).toInt()))
            list.addView(row)
        }
        list.addView(TextView(context).apply {
            text = "+  Add folder"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = sdRoundedBg(Color.parseColor("#16A34A"), 14 * density)
            setOnClickListener { onAddFolder() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight).apply { bottomMargin = rowGap })

        // ---------- add apps ----------
        list.addView(sectionTitle("Add apps", if (allApps.isEmpty()) "Loading apps\u2026" else "Tap an app to add it to the deck"))
        allApps.filter { it.pkg !in pinned }.forEach { app ->
            val row = baseRow()
            row.addView(iconView(app.pkg, app), LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt()))
            row.addView(nameView(app.label), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(roundButton("+", "#16A34A") { addApp(app.pkg) }, LinearLayout.LayoutParams((30 * density).toInt(), (30 * density).toInt()))
            row.setOnClickListener { addApp(app.pkg) }
            list.addView(row)
        }
    }

    private fun addApp(pkg: String) {
        if (pkg in pinned) return
        pinned.add(pkg)
        onChanged(pinned.toList())
        val keep = scroll.scrollY
        render()
        scroll.post { scroll.scrollTo(0, keep) }
    }

    /** Hold a row, then drag it. Other rows slide out of the way; the new order is saved on release. */
    private inner class ReorderTouch(private val group: ReorderGroup, private val fromIndex: Int) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var lastY = 0f
        private var startScroll = 0
        private var lifted = false
        private var target = fromIndex
        private var autoScroll: Runnable? = null
        private var rowView: View? = null
        private val shifts = HashMap<Int, Int>()
        private val longPress = Runnable { lift() }

        private fun lift() {
            val v = rowView ?: return
            lifted = true
            startScroll = scroll.scrollY
            v.parent?.requestDisallowInterceptTouchEvent(true)
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            v.elevation = 14 * density
            v.animate().scaleX(1.04f).scaleY(1.04f).setDuration(110).start()
            val tick = object : Runnable {
                override fun run() {
                    if (!lifted) return
                    val loc = IntArray(2)
                    scroll.getLocationOnScreen(loc)
                    val edge = 56 * density
                    when {
                        lastY < loc[1] + edge -> scroll.scrollBy(0, -(10 * density).toInt())
                        lastY > loc[1] + scroll.height - edge -> scroll.scrollBy(0, (10 * density).toInt())
                    }
                    updateDrag()
                    handler.postDelayed(this, 16L)
                }
            }
            autoScroll = tick
            handler.postDelayed(tick, 16L)
        }

        private fun updateDrag() {
            val v = rowView ?: return
            val rows = group.rows
            if (rows.isEmpty()) return
            val total = (lastY - downY) + (scroll.scrollY - startScroll)
            v.translationY = total
            val step = rowHeight + rowGap
            target = (fromIndex + (total / step).roundToInt()).coerceIn(0, rows.size - 1)
            rows.forEachIndexed { k, row ->
                if (k == fromIndex) return@forEachIndexed
                val shift = when {
                    target > fromIndex && k in (fromIndex + 1)..target -> -step
                    target < fromIndex && k in target until fromIndex -> step
                    else -> 0
                }
                if ((shifts[k] ?: 0) != shift) {
                    shifts[k] = shift
                    row.animate().translationY(shift.toFloat()).setDuration(120).start()
                }
            }
        }

        private fun finish(commit: Boolean) {
            handler.removeCallbacks(longPress)
            autoScroll?.let { handler.removeCallbacks(it) }
            autoScroll = null
            val wasLifted = lifted
            lifted = false
            rowView?.parent?.requestDisallowInterceptTouchEvent(false)
            if (wasLifted && commit && target != fromIndex) {
                val item = group.items.removeAt(fromIndex)
                group.items.add(target, item)
                group.onCommit()
                render()
            } else if (wasLifted) {
                group.rows.forEach { it.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(120).start(); it.elevation = 0f }
            }
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            rowView = v
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; lastY = e.rawY
                    lifted = false
                    target = fromIndex
                    handler.postDelayed(longPress, 350L)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    lastY = e.rawY
                    if (!lifted) {
                        if (abs(e.rawX - downX) > touchSlop || abs(e.rawY - downY) > touchSlop) handler.removeCallbacks(longPress)
                    } else {
                        updateDrag()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> { finish(true); return true }
                MotionEvent.ACTION_CANCEL -> { finish(false); return true }
            }
            return false
        }
    }
}
