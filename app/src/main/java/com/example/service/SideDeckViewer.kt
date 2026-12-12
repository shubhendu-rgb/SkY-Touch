package com.example.service

import android.content.ClipData
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

/**
 * The Side Deck "Easy Media Viewer": big photo / video tiles, a Documents view fed by the folders the user
 * added, and a Recent view that mixes both.
 *  - tap opens an item,
 *  - hold selects it (tap more to add / remove),
 *  - keep holding and drag to drop the selection into another app.
 */
class SideDeckViewer(
    private val context: Context,
    private val handler: Handler,
    private var innerWidthPx: Int,
    private var columns: Int,
    startTab: Int,
    private val onOpen: (FileItem) -> Unit,
    private val onNeedPermission: () -> Unit,
    private val onAddFolder: () -> Unit,
    private val onDragBegan: () -> Unit,
    private val onColumnsToggle: (Int) -> Unit
) {
    companion object {
        const val TAB_RECENT = 0
        const val TAB_IMAGES = 1
        const val TAB_DOCS = 2
    }

    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val gap = (6 * density).toInt()
    private val pageSize = 40

    private var tab = startTab
    private var renderToken = 0
    private var docFilter: String? = null
    private val docCache = HashMap<String, List<FileItem>>()
    private val selected = LinkedHashMap<String, FileItem>()
    private val itemViews = HashMap<String, View>()

    private val titleView = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 16f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val colButton = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 18f
        gravity = Gravity.CENTER
        background = sdRoundedBg(Color.parseColor("#26FFFFFF"), 16 * density)
        setOnClickListener { onColumnsToggle(if (columns == 1) 2 else 1) }
    }
    private val selectionBar = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 11f
        gravity = Gravity.CENTER
        visibility = View.GONE
        background = sdRoundedBg(Color.parseColor("#4F46E5"), 12 * density)
        setPadding((6 * density).toInt(), (5 * density).toInt(), (6 * density).toInt(), (5 * density).toInt())
        setOnClickListener { clearSelection() }
    }
    private val contentHolder = FrameLayout(context)
    private val tabIcons = ArrayList<TextView>()
    private val tabLabels = ArrayList<TextView>()
    private val tabButtons = ArrayList<View>()

    val view: LinearLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    init {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = (4 * density).toInt()
        })
        header.addView(colButton, LinearLayout.LayoutParams((32 * density).toInt(), (32 * density).toInt()))
        view.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (2 * density).toInt()
            bottomMargin = (8 * density).toInt()
        })
        view.addView(selectionBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (6 * density).toInt()
        })
        view.addView(contentHolder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // bottom tabs
        view.addView(View(context).apply { setBackgroundColor(Color.parseColor("#22FFFFFF")) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = (6 * density).toInt() })
        val tabBar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val defs = listOf(
            Triple(TAB_RECENT, "\uD83D\uDD52", "Recent"),
            Triple(TAB_IMAGES, "\uD83D\uDDBC\uFE0F", "Images"),
            Triple(TAB_DOCS, "\uD83D\uDCC4", "Documents")
        )
        defs.forEach { (id, icon, label) ->
            val iconTv = TextView(context).apply { text = icon; textSize = 19f; gravity = Gravity.CENTER }
            val labelTv = TextView(context).apply {
                text = label
                textSize = 9.5f
                gravity = Gravity.CENTER
                maxLines = 1
                setTextColor(Color.WHITE)
            }
            val btn = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, (6 * density).toInt(), 0, (2 * density).toInt())
                addView(iconTv)
                addView(labelTv)
                setOnClickListener { showTab(id) }
            }
            tabIcons.add(iconTv); tabLabels.add(labelTv); tabButtons.add(btn)
            tabBar.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        view.addView(tabBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        updateChrome()
        render()
    }

    // ---------- public ----------

    fun hasSelection(): Boolean = selected.isNotEmpty()

    fun clearSelection() {
        selected.clear()
        itemViews.values.forEach { applySelectionVisual(it, false) }
        updateBar()
    }

    fun showTab(newTab: Int) {
        if (newTab == tab) return
        tab = newTab
        selected.clear()
        updateBar()
        updateChrome()
        render()
    }

    /** The deck width changed (1 / 2 columns): lay everything out again. */
    fun applyLayout(newInnerWidthPx: Int, newColumns: Int) {
        innerWidthPx = newInnerWidthPx
        columns = newColumns
        updateChrome()
        render()
    }

    // ---------- chrome ----------

    private fun updateChrome() {
        titleView.text = when (tab) {
            TAB_RECENT -> "Recent files"
            TAB_IMAGES -> "Images"
            else -> "Documents"
        }
        colButton.text = if (columns == 1) "\u229E" else "\u25AD"
        colButton.visibility = if (tab == TAB_DOCS) View.GONE else View.VISIBLE
        tabButtons.forEachIndexed { i, b ->
            val on = i == tab
            b.alpha = if (on) 1f else 0.5f
            tabLabels[i].setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
    }

    private fun updateBar() {
        if (selected.isEmpty()) {
            selectionBar.visibility = View.GONE
        } else {
            selectionBar.visibility = View.VISIBLE
            selectionBar.text = "${selected.size} selected  \u2715"
        }
    }

    private fun tileW(): Int = (innerWidthPx / columns - gap).coerceAtLeast(40)
    private fun tileH(): Int = (tileW() * (if (columns == 1) 0.68f else 0.95f)).toInt()

    // ---------- rendering ----------

    private fun render() {
        renderToken++
        val token = renderToken
        itemViews.clear()
        contentHolder.removeAllViews()
        when (tab) {
            TAB_IMAGES -> renderImages(token)
            TAB_DOCS -> renderDocs(token)
            else -> renderRecent(token)
        }
    }

    private fun newGridScroll(): Pair<ScrollView, GridLayout> {
        val grid = GridLayout(context).apply { columnCount = columns }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(grid, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        contentHolder.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return scroll to grid
    }

    private fun addGridMessage(grid: GridLayout, text: String, onClick: (() -> Unit)? = null) {
        val tv = TextView(context).apply {
            this.text = text
            setTextColor(Color.parseColor("#B8FFFFFF"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding((8 * density).toInt(), (16 * density).toInt(), (8 * density).toInt(), (16 * density).toInt())
            if (onClick != null) setOnClickListener { onClick() }
        }
        grid.addView(tv, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(0, columns)).apply {
            width = innerWidthPx - gap
        })
    }

    private fun renderImages(token: Int) {
        val (scroll, grid) = newGridScroll()
        if (!SideDeckMedia.hasPermission(context)) {
            addGridMessage(grid, "Allow photo & video access.\nTap to open SkY Touch.") { onNeedPermission() }
            return
        }
        var loaded = 0
        var loading = false
        var end = false

        fun loadMore() {
            if (loading || end) return
            loading = true
            val offset = loaded
            Thread {
                val items = SideDeckMedia.query(context, offset, pageSize)
                handler.post {
                    if (token != renderToken) return@post
                    loading = false
                    if (items.size < pageSize) end = true
                    loaded += items.size
                    items.forEach { addTile(grid, it) }
                    if (loaded == 0) addGridMessage(grid, "No photos or videos found")
                }
            }.start()
        }

        scroll.viewTreeObserver.addOnScrollChangedListener {
            val child = scroll.getChildAt(0) ?: return@addOnScrollChangedListener
            if (token == renderToken && !loading && !end &&
                child.height - (scroll.scrollY + scroll.height) < tileH() * 2
            ) loadMore()
        }
        loadMore()
    }

    private fun renderRecent(token: Int) {
        val (_, grid) = newGridScroll()
        val hasMedia = SideDeckMedia.hasPermission(context)
        val folders = SideDeckPrefs.folders(context)
        if (!hasMedia && folders.isEmpty()) {
            addGridMessage(grid, "Allow photo & video access.\nTap to open SkY Touch.") { onNeedPermission() }
            return
        }
        Thread {
            val media = if (hasMedia) SideDeckMedia.query(context, 0, 40) else emptyList()
            val docs = ArrayList<FileItem>()
            folders.forEach { f ->
                val cached = synchronized(docCache) { docCache[f.uri] }
                val list = cached ?: SideDeckDocs.list(context, f).also { synchronized(docCache) { docCache[f.uri] = it } }
                docs.addAll(list)
            }
            val merged = (media + docs).sortedByDescending { it.dateMs }.take(50)
            handler.post {
                if (token != renderToken) return@post
                if (merged.isEmpty()) addGridMessage(grid, "No recent files yet")
                else merged.forEach { addTile(grid, it) }
            }
        }.start()
    }

    private fun renderDocs(token: Int) {
        val folders = SideDeckPrefs.folders(context)
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        contentHolder.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        if (folders.isEmpty()) {
            col.addView(TextView(context).apply {
                text = "No folders yet.\nAdd a folder to see its files here. You can also add folders from the + button of the deck."
                setTextColor(Color.parseColor("#B8FFFFFF"))
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding((8 * density).toInt(), (16 * density).toInt(), (8 * density).toInt(), (10 * density).toInt())
            })
            col.addView(TextView(context).apply {
                text = "Add folder"
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = sdRoundedBg(Color.parseColor("#4F46E5"), 20 * density)
                setPadding((18 * density).toInt(), (10 * density).toInt(), (18 * density).toInt(), (10 * density).toInt())
                setOnClickListener { onAddFolder() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            return
        }

        val chipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipRow)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (6 * density).toInt()
        })

        val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(listCol, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        fun chip(label: String, on: Boolean, onClick: () -> Unit): TextView = TextView(context).apply {
            text = label
            textSize = 11f
            maxLines = 1
            setTextColor(Color.WHITE)
            background = sdRoundedBg(Color.parseColor(if (on) "#4F46E5" else "#26FFFFFF"), 14 * density)
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            setOnClickListener { onClick() }
        }

        fun fill() {
            listCol.removeAllViews()
            itemViews.clear()
            val items = folders
                .filter { docFilter == null || it.uri == docFilter }
                .flatMap { synchronized(docCache) { docCache[it.uri] } ?: emptyList() }
                .sortedByDescending { it.dateMs }
                .take(250)
            if (items.isEmpty()) {
                listCol.addView(TextView(context).apply {
                    text = "No files in this folder"
                    setTextColor(Color.parseColor("#B8FFFFFF"))
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setPadding(0, (16 * density).toInt(), 0, 0)
                })
            } else {
                items.forEach { item ->
                    val row = docRow(item)
                    listCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (56 * density).toInt()).apply {
                        bottomMargin = (6 * density).toInt()
                    })
                    registerItem(item, row)
                }
            }
        }

        fun buildChips() {
            chipRow.removeAllViews()
            fun add(v: View) = chipRow.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (6 * density).toInt()
            })
            add(chip("All", docFilter == null) { docFilter = null; buildChips(); fill() })
            folders.forEach { f -> add(chip(f.name, docFilter == f.uri) { docFilter = f.uri; buildChips(); fill() }) }
            add(chip("+ Folder", false) { onAddFolder() })
        }
        buildChips()

        listCol.addView(TextView(context).apply {
            text = "Loading…"
            setTextColor(Color.parseColor("#B8FFFFFF"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, (16 * density).toInt(), 0, 0)
        })
        Thread {
            folders.forEach { f ->
                val has = synchronized(docCache) { docCache.containsKey(f.uri) }
                if (!has) {
                    val list = SideDeckDocs.list(context, f)
                    synchronized(docCache) { docCache[f.uri] = list }
                }
            }
            handler.post { if (token == renderToken) fill() }
        }.start()
    }

    // ---------- item views ----------

    private fun overlay(): TextView = TextView(context).apply {
        tag = "sel"
        text = "\u2713"
        setTextColor(Color.WHITE)
        textSize = 22f
        gravity = Gravity.CENTER
        background = sdRoundedBg(Color.parseColor("#994F46E5"), 12 * density)
        visibility = View.GONE
    }

    private fun roundOutline(radiusDp: Float) = object : ViewOutlineProvider() {
        override fun getOutline(v: View, outline: android.graphics.Outline) {
            outline.setRoundRect(0, 0, v.width, v.height, radiusDp * density)
        }
    }

    private fun extBadge(item: FileItem, sizeDp: Int, textSp: Float): TextView = TextView(context).apply {
        text = item.extension.take(4)
        setTextColor(Color.WHITE)
        textSize = textSp
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = sdRoundedBg(SideDeckFormat.extensionColor(item.extension), 10 * density)
        layoutParams = FrameLayout.LayoutParams((sizeDp * density).toInt(), (sizeDp * density).toInt(), Gravity.CENTER)
    }

    private fun mediaTile(item: FileItem): FrameLayout {
        val w = tileW()
        val h = tileH()
        val tile = FrameLayout(context).apply {
            background = sdRoundedBg(Color.parseColor("#26FFFFFF"), 14 * density)
            outlineProvider = roundOutline(14f)
            clipToOutline = true
        }
        val img = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        tile.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (item.kind == FileItem.KIND_VIDEO) {
            tile.addView(TextView(context).apply {
                text = if (item.durationMs > 0) SideDeckFormat.duration(item.durationMs) else "\u25B6"
                setTextColor(Color.WHITE)
                textSize = 11f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = sdRoundedBg(Color.parseColor("#99000000"), 12 * density)
                setPadding((8 * density).toInt(), (3 * density).toInt(), (8 * density).toInt(), (3 * density).toInt())
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = (8 * density).toInt(); bottomMargin = (8 * density).toInt()
            })
        }
        tile.addView(overlay(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        SideDeckMedia.loadThumb(context, handler, item, w, h) { bmp -> if (bmp != null) img.setImageBitmap(bmp) }
        return tile
    }

    private fun docTile(item: FileItem): FrameLayout {
        val w = tileW()
        val h = tileH()
        val tile = FrameLayout(context).apply {
            background = sdRoundedBg(Color.parseColor("#33FFFFFF"), 14 * density)
            outlineProvider = roundOutline(14f)
            clipToOutline = true
        }
        val badge = extBadge(item, if (columns == 1) 54 else 42, if (columns == 1) 16f else 13f)
        val img = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        tile.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tile.addView(badge)
        tile.addView(TextView(context).apply {
            text = item.name
            setTextColor(Color.WHITE)
            textSize = 10f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setBackgroundColor(Color.parseColor("#88000000"))
            setPadding((6 * density).toInt(), (3 * density).toInt(), (6 * density).toInt(), (3 * density).toInt())
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        tile.addView(overlay(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        SideDeckMedia.loadThumb(context, handler, item, w, h) { bmp ->
            if (bmp != null) { img.setImageBitmap(bmp); badge.visibility = View.GONE }
        }
        return tile
    }

    private fun docRow(item: FileItem): FrameLayout {
        val row = FrameLayout(context).apply {
            background = sdRoundedBg(Color.parseColor("#1FFFFFFF"), 14 * density)
            outlineProvider = roundOutline(14f)
            clipToOutline = true
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
        }
        val badgeHolder = FrameLayout(context)
        badgeHolder.addView(extBadge(item, 38, 11f))
        content.addView(badgeHolder, LinearLayout.LayoutParams((38 * density).toInt(), (38 * density).toInt()))
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((8 * density).toInt(), 0, 0, 0)
        }
        texts.addView(TextView(context).apply {
            text = item.name
            setTextColor(Color.WHITE)
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        texts.addView(TextView(context).apply {
            text = listOf(SideDeckFormat.size(item.size), SideDeckFormat.date(item.dateMs)).filter { it.isNotEmpty() }.joinToString(" \u00B7 ")
            setTextColor(Color.parseColor("#99FFFFFF"))
            textSize = 10f
            maxLines = 1
        })
        content.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        row.addView(overlay(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return row
    }

    private fun addTile(grid: GridLayout, item: FileItem) {
        val v = if (item.kind == FileItem.KIND_DOC) docTile(item) else mediaTile(item)
        grid.addView(v, GridLayout.LayoutParams().apply {
            width = tileW()
            height = tileH()
            setMargins(gap / 2, gap / 2, gap / 2, gap / 2)
        })
        registerItem(item, v)
    }

    private fun registerItem(item: FileItem, v: View) {
        v.setOnTouchListener(ItemTouch(item, v))
        itemViews[item.key] = v
        if (selected.containsKey(item.key)) applySelectionVisual(v, true)
    }

    private fun applySelectionVisual(v: View, on: Boolean) {
        (v as? ViewGroup)?.findViewWithTag<View>("sel")?.visibility = if (on) View.VISIBLE else View.GONE
        v.animate().scaleX(if (on) 0.95f else 1f).scaleY(if (on) 0.95f else 1f).setDuration(110).start()
    }

    private fun toggle(item: FileItem, v: View) {
        val on = if (selected.containsKey(item.key)) { selected.remove(item.key); false } else { selected[item.key] = item; true }
        applySelectionVisual(v, on)
        updateBar()
    }

    private inner class ItemTouch(private val item: FileItem, private val v: View) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var armed = false
        private var moved = false
        private var dragStarted = false
        private val longPress = Runnable {
            armed = true
            if (!selected.containsKey(item.key)) toggle(item, v)
            v.parent?.requestDisallowInterceptTouchEvent(true)
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }

        override fun onTouch(view: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    armed = false; moved = false; dragStarted = false
                    handler.postDelayed(longPress, 380L)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val far = abs(e.rawX - downX) > touchSlop || abs(e.rawY - downY) > touchSlop
                    if (!armed) {
                        if (far) { moved = true; handler.removeCallbacks(longPress) }
                    } else if (far && !dragStarted) {
                        startDrag()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (!armed && !moved) {
                        if (selected.isNotEmpty()) toggle(item, v) else onOpen(item)
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    return true
                }
            }
            return false
        }

        private fun startDrag() {
            val items = selected.values.toList().ifEmpty { listOf(item) }
            val clip = ClipData.newUri(context.contentResolver, "SkY Touch files", items.first().uri)
            items.drop(1).forEach { clip.addItem(ClipData.Item(it.uri)) }
            val flags = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ
            val ok = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    v.startDragAndDrop(clip, CountShadow(v, items.size), null, flags)
                } else false
            } catch (_: Exception) {
                false
            }
            if (ok) {
                dragStarted = true
                onDragBegan()
            }
        }
    }

    /** Drag shadow: the item plus a count badge when several items are dragged. */
    private inner class CountShadow(v: View, private val count: Int) : View.DragShadowBuilder(v) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
            val w = view.width
            val h = view.height
            outShadowSize.set(w, h)
            outShadowTouchPoint.set(w / 2, h / 2)
        }

        override fun onDrawShadow(canvas: Canvas) {
            super.onDrawShadow(canvas)
            if (count > 1) {
                val r = 11 * density
                val cx = view.width - r - 4 * density
                val cy = r + 4 * density
                paint.color = Color.parseColor("#4F46E5")
                canvas.drawCircle(cx, cy, r, paint)
                paint.color = Color.WHITE
                paint.textSize = 12 * density
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText(count.toString(), cx, cy + 4 * density, paint)
            }
        }
    }
}
