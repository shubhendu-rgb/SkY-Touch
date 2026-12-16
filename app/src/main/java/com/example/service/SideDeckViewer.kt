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
import com.example.R
import kotlin.math.abs

/**
 * The Side Deck "Easy Media Viewer": big photo / video tiles, a Files view fed by the folders the user
 * added, and a Recent view that mixes both.
 *  - tap opens an item,
 *  - hold selects it (tap more to add / remove),
 *  - keep holding and drag to drop the selection into another app. If that app does not accept drops, the
 *    selection is shared with it instead (see NotchAccessibilityService.onSideDeckDragFinished).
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
    /** A drag started; gets the files that are being dragged. */
    private val onDragBegan: (List<FileItem>) -> Unit,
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

    // Lazy previews: a tile only decodes its picture when it is (almost) on screen. This keeps scrolling smooth
    // because the phone is not busy decoding 50 pictures nobody is looking at.
    private var activeScroll: ScrollView? = null
    private var activeGrid: GridLayout? = null
    private val visibleLoadRunnable = Runnable { loadVisibleThumbs() }

    private class Tile(context: Context) : FrameLayout(context) {
        var loader: (() -> Unit)? = null
        var loading = false
        var done = false
    }

    private fun scheduleVisibleLoad(delayMs: Long = 30L) {
        handler.removeCallbacks(visibleLoadRunnable)
        handler.postDelayed(visibleLoadRunnable, delayMs)
    }

    private fun tileNearViewport(tile: View, scroll: ScrollView): Boolean {
        val margin = scroll.height
        val top = tile.top
        val bottom = tile.bottom
        return bottom >= scroll.scrollY - margin && top <= scroll.scrollY + scroll.height + margin
    }

    private fun loadVisibleThumbs() {
        val scroll = activeScroll ?: return
        val grid = activeGrid ?: return
        if (scroll.height == 0) { scheduleVisibleLoad(60L); return }
        var notLaidOutYet = false
        for (i in 0 until grid.childCount) {
            val t = grid.getChildAt(i) as? Tile ?: continue
            if (t.done || t.loading) continue
            // tiles that were just added have no position yet: wait for the layout instead of loading all of them
            if (t.height == 0) { notLaidOutYet = true; continue }
            if (tileNearViewport(t, scroll)) {
                t.loading = true
                t.loader?.invoke()
            }
        }
        if (notLaidOutYet) scheduleVisibleLoad(40L)
    }

    private fun watchScroll(scroll: ScrollView, grid: GridLayout) {
        activeScroll = scroll
        activeGrid = grid
        scroll.viewTreeObserver.addOnScrollChangedListener { scheduleVisibleLoad() }
    }

    /** Starts a preview load for this tile. If the tile is scrolled far away before it starts, it is skipped and retried later. */
    private fun startThumb(tile: Tile, item: FileItem, token: Int, w: Int, h: Int, onBitmap: (android.graphics.Bitmap) -> Unit) {
        var skipped = false
        SideDeckMedia.loadThumb(
            context, handler, item, w, h,
            stillWanted = {
                val s = activeScroll
                val ok = token == renderToken && tile.isAttachedToWindow && (s == null || tileNearViewport(tile, s))
                if (!ok) skipped = true
                ok
            }
        ) { bmp ->
            tile.loading = false
            if (bmp != null) { onBitmap(bmp); tile.done = true }
            else if (!skipped) tile.done = true // really has no preview, do not retry
        }
    }

    private val titleView = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 16f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val colButton = ImageView(context).apply {
        setColorFilter(Color.WHITE)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding((7 * density).toInt(), (7 * density).toInt(), (7 * density).toInt(), (7 * density).toInt())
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
    private val tabIcons = ArrayList<ImageView>()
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
        // Icon-only tabs (Material icons, no labels)
        val defs = listOf(
            Triple(TAB_RECENT, R.drawable.ic_tab_recent, "Recent"),
            Triple(TAB_IMAGES, R.drawable.ic_tab_image, "Images"),
            Triple(TAB_DOCS, R.drawable.ic_tab_files, "Files")
        )
        defs.forEach { (id, iconRes, desc) ->
            val iconTv = ImageView(context).apply {
                setImageResource(iconRes)
                setColorFilter(Color.WHITE)
                contentDescription = desc
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val btn = FrameLayout(context).apply {
                setPadding(0, (4 * density).toInt(), 0, (2 * density).toInt())
                addView(iconTv, FrameLayout.LayoutParams((26 * density).toInt(), (26 * density).toInt(), Gravity.CENTER))
                setOnClickListener { showTab(id) }
            }
            tabIcons.add(iconTv); tabButtons.add(btn)
            tabBar.addView(btn, LinearLayout.LayoutParams(0, (40 * density).toInt(), 1f))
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
            else -> "Files"
        }
        // shows the layout you will switch to
        colButton.setImageResource(if (columns == 1) R.drawable.ic_columns_grid else R.drawable.ic_columns_single)
        colButton.contentDescription = if (columns == 1) "Two columns" else "One column"
        colButton.visibility = View.VISIBLE
        tabButtons.forEachIndexed { i, b ->
            val on = i == tab
            tabIcons[i].alpha = if (on) 1f else 0.5f
            b.background = if (on) sdRoundedBg(Color.parseColor("#26FFFFFF"), 14 * density) else null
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
        handler.removeCallbacks(visibleLoadRunnable)
        activeScroll = null
        activeGrid = null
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
        watchScroll(scroll, grid)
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
            addGridMessage(grid, "Allow photo access.\nTap to open SkY Touch.") { onNeedPermission() }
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
                val items = SideDeckMedia.query(context, offset, pageSize, includeVideos = false)
                handler.post {
                    if (token != renderToken) return@post
                    loading = false
                    if (items.size < pageSize) end = true
                    loaded += items.size
                    items.forEach { addTile(grid, it) }
                    if (loaded == 0) addGridMessage(grid, "No images found")
                    scheduleVisibleLoad(0L)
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
        val (scroll, grid) = newGridScroll()
        val hasMedia = SideDeckMedia.hasPermission(context)
        val folders = SideDeckPrefs.folders(context)
        if (!hasMedia && folders.isEmpty()) {
            addGridMessage(grid, "Allow photo & video access.\nTap to open SkY Touch.") { onNeedPermission() }
            return
        }

        // Photos and videos come page by page (scroll down for more). Files from the added folders are mixed in by date.
        // A loaded item is only shown once every newer photo / video is loaded too, so the order is always right.
        val pool = ArrayList<FileItem>()
        var mediaLoaded = 0
        var mediaEnd = !hasMedia
        var cutoff = Long.MAX_VALUE
        var loading = true
        var shownAny = false

        fun flush() {
            val ready = pool.filter { mediaEnd || it.dateMs >= cutoff }.sortedByDescending { it.dateMs }
            if (ready.isNotEmpty()) {
                pool.removeAll(ready.toSet())
                ready.forEach { addTile(grid, it) }
                shownAny = true
            }
            if (!shownAny && mediaEnd && !loading) addGridMessage(grid, "No recent files yet")
        }

        fun loadMore(first: Boolean) {
            if (!first && (loading || mediaEnd)) return
            loading = true
            val offset = mediaLoaded
            Thread {
                val items = if (hasMedia) SideDeckMedia.query(context, offset, pageSize) else emptyList()
                var docs: List<FileItem> = emptyList()
                if (first && folders.isNotEmpty()) {
                    val all = ArrayList<FileItem>()
                    folders.forEach { f ->
                        val cached = synchronized(docCache) { docCache[f.uri] }
                        val list = cached ?: SideDeckDocs.list(context, f).also { synchronized(docCache) { docCache[f.uri] = it } }
                        all.addAll(list)
                    }
                    // A photo / video that is also inside an added folder used to show up twice (once as a photo
                    // tile, once as a file tile). Only keep the files that MediaStore does not already list.
                    val known: Set<String> = if (hasMedia) SideDeckMedia.allSignatures(context) else emptySet()
                    val seen = HashSet<String>()
                    docs = all.filter { d ->
                        val sg = SideDeckMedia.signature(d.name, d.size)
                        val isVisual = d.mime.startsWith("image/") || d.mime.startsWith("video/")
                        if (d.size > 0 && isVisual && sg in known) false else seen.add(d.key)
                    }
                }
                handler.post {
                    if (token != renderToken) return@post
                    loading = false
                    mediaLoaded += items.size
                    if (items.size < pageSize) mediaEnd = true else cutoff = items.last().dateMs
                    pool.addAll(items)
                    pool.addAll(docs)
                    flush()
                    // not enough tiles to fill the deck yet: keep loading
                    scroll.post {
                        val child = scroll.getChildAt(0)
                        if (token == renderToken && !mediaEnd && child != null && child.height < scroll.height * 2) loadMore(false)
                    }
                    scheduleVisibleLoad(0L)
                }
            }.start()
        }

        scroll.viewTreeObserver.addOnScrollChangedListener {
            val child = scroll.getChildAt(0) ?: return@addOnScrollChangedListener
            if (token == renderToken && !loading && !mediaEnd &&
                child.height - (scroll.scrollY + scroll.height) < tileH() * 3
            ) loadMore(false)
        }
        loadMore(true)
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

        // Same preview tiles as the Recent tab (photos and videos in the folders show a real preview)
        val grid = GridLayout(context).apply { columnCount = columns }
        col.addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(grid, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            watchScroll(this, grid)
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
            grid.removeAllViews()
            itemViews.clear()
            val items = folders
                .filter { docFilter == null || it.uri == docFilter }
                .flatMap { synchronized(docCache) { docCache[it.uri] } ?: emptyList() }
                .sortedByDescending { it.dateMs }
                .take(250)
            if (items.isEmpty()) addGridMessage(grid, "No files in this folder")
            else items.forEach { addTile(grid, it) }
            scheduleVisibleLoad(0L)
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

        addGridMessage(grid, "Loading…")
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
        val tile = Tile(context).apply {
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
        val token = renderToken
        tile.loader = { startThumb(tile, item, token, w, h) { bmp -> img.setImageBitmap(bmp) } }
        return tile
    }

    private fun docTile(item: FileItem): FrameLayout {
        val w = tileW()
        val h = tileH()
        val tile = Tile(context).apply {
            background = sdRoundedBg(Color.parseColor("#33FFFFFF"), 14 * density)
            outlineProvider = roundOutline(14f)
            clipToOutline = true
        }
        val badge = extBadge(item, if (columns == 1) 54 else 42, if (columns == 1) 16f else 13f)
        val img = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        tile.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tile.addView(badge)
        if (item.mime.startsWith("video/")) {
            tile.addView(TextView(context).apply {
                text = "\u25B6"
                setTextColor(Color.WHITE)
                textSize = 12f
                gravity = Gravity.CENTER
                background = sdRoundedBg(Color.parseColor("#99000000"), 14 * density)
            }, FrameLayout.LayoutParams((28 * density).toInt(), (28 * density).toInt(), Gravity.TOP or Gravity.START).apply {
                leftMargin = (8 * density).toInt(); topMargin = (8 * density).toInt()
            })
        }
        val isVisualMedia = item.mime.startsWith("image/") || item.mime.startsWith("video/")
        val infoBar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#88000000"))
            setPadding((6 * density).toInt(), (3 * density).toInt(), (6 * density).toInt(), (3 * density).toInt())
        }
        infoBar.addView(TextView(context).apply {
            text = item.name
            setTextColor(Color.WHITE)
            textSize = 10f
            maxLines = if (isVisualMedia) 2 else 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        // size and date only for real files (not for photos and videos)
        if (!isVisualMedia) {
            val meta = listOf(SideDeckFormat.size(item.size), SideDeckFormat.date(item.dateMs))
                .filter { it.isNotEmpty() }.joinToString(" \u00B7 ")
            if (meta.isNotEmpty()) {
                infoBar.addView(TextView(context).apply {
                    text = meta
                    setTextColor(Color.parseColor("#B3FFFFFF"))
                    textSize = 9f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
        }
        // photos and videos show only the preview, no name bar
        if (!isVisualMedia) tile.addView(infoBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        tile.addView(overlay(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val token = renderToken
        tile.loader = { startThumb(tile, item, token, w, h) { bmp -> img.setImageBitmap(bmp); badge.visibility = View.GONE } }
        return tile
    }

    private fun addTile(grid: GridLayout, item: FileItem) {
        val v = if (item.kind == FileItem.KIND_DOC) docTile(item) else mediaTile(item)
        grid.addView(v, GridLayout.LayoutParams().apply {
            width = tileW()
            height = tileH()
            setMargins(gap / 2, gap / 2, gap / 2, gap / 2)
        })
        registerItem(item, v)
        scheduleVisibleLoad()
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
                onDragBegan(items)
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
