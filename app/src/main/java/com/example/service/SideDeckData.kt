package com.example.service

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Point
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal fun sdRoundedBg(color: Int, radiusPx: Float): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(color)
    }

/** The system controls that can be shown in the Side Deck. */
object SideDeckTools {
    const val SCREENSHOT = "screenshot"
    const val QUICK_SETTINGS = "quick_settings"
    const val FLASHLIGHT = "flashlight"
    const val LOCK = "lock"
    const val SCREEN_RECORD = "screen_record"
    const val AUDIO_RECORD = "audio_record"
    const val RECENT_FILES = "recent_files"

    val ALL = listOf(SCREENSHOT, QUICK_SETTINGS, FLASHLIGHT, LOCK, SCREEN_RECORD, AUDIO_RECORD, RECENT_FILES)

    fun label(id: String): String = when (id) {
        SCREENSHOT -> "Screenshot"
        QUICK_SETTINGS -> "Quick Settings"
        FLASHLIGHT -> "Flashlight"
        LOCK -> "Lock Screen"
        SCREEN_RECORD -> "Screen Recording"
        AUDIO_RECORD -> "Audio Recorder"
        RECENT_FILES -> "Recent Files"
        else -> id
    }
}

class SideDeckFolder(val uri: String, val name: String)

/** Extra Side Deck settings kept in SharedPreferences (no database change, nothing existing is touched). */
object SideDeckPrefs {
    private const val PREFS = "side_deck_extra_prefs"
    private const val KEY_MEDIA_VIEWER = "media_viewer_mode"
    private const val KEY_COLUMNS = "media_columns"
    private const val KEY_APP_NAMES = "show_app_names"
    private const val KEY_TOOL_ORDER = "tool_order"
    private const val KEY_TOOL_HIDDEN = "tool_hidden"
    private const val KEY_FOLDERS = "doc_folders"
    private const val KEY_APP_COLUMNS = "app_columns"
    private const val KEY_DECK_WIDTH = "deck_width_percent"
    private const val KEY_DECK_HEIGHT = "deck_height_percent"

    private fun p(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isMediaViewer(context: Context): Boolean = p(context).getBoolean(KEY_MEDIA_VIEWER, false)
    fun setMediaViewer(context: Context, enabled: Boolean) {
        p(context).edit().putBoolean(KEY_MEDIA_VIEWER, enabled).apply()
    }

    /** 1 = one big column, 2 = two columns */
    fun columns(context: Context): Int = p(context).getInt(KEY_COLUMNS, 1).coerceIn(1, 2)
    fun setColumns(context: Context, columns: Int) {
        p(context).edit().putInt(KEY_COLUMNS, columns.coerceIn(1, 2)).apply()
    }

    /** Layout of the apps / controls deck: 1 = one column, 2 = two columns. */
    fun appColumns(context: Context): Int = p(context).getInt(KEY_APP_COLUMNS, 1).coerceIn(1, 2)
    fun setAppColumns(context: Context, columns: Int) {
        p(context).edit().putInt(KEY_APP_COLUMNS, columns.coerceIn(1, 2)).apply()
    }

    /** Deck width as a percentage of the normal width (85..150). */
    const val WIDTH_MIN = 85
    const val WIDTH_MAX = 150
    fun deckWidthPercent(context: Context): Int = p(context).getInt(KEY_DECK_WIDTH, 100).coerceIn(WIDTH_MIN, WIDTH_MAX)
    fun setDeckWidthPercent(context: Context, percent: Int) {
        p(context).edit().putInt(KEY_DECK_WIDTH, percent.coerceIn(WIDTH_MIN, WIDTH_MAX)).apply()
    }

    /** Deck length (height) as a percentage of the screen height (40..95). */
    const val HEIGHT_MIN = 40
    const val HEIGHT_MAX = 95
    fun deckHeightPercent(context: Context): Int = p(context).getInt(KEY_DECK_HEIGHT, 78).coerceIn(HEIGHT_MIN, HEIGHT_MAX)
    fun setDeckHeightPercent(context: Context, percent: Int) {
        p(context).edit().putInt(KEY_DECK_HEIGHT, percent.coerceIn(HEIGHT_MIN, HEIGHT_MAX)).apply()
    }

    fun showAppNames(context: Context): Boolean = p(context).getBoolean(KEY_APP_NAMES, false)
    fun setShowAppNames(context: Context, show: Boolean) {
        p(context).edit().putBoolean(KEY_APP_NAMES, show).apply()
    }

    /** Saved order of the system controls; controls added in newer versions are appended. */
    fun toolOrder(context: Context): List<String> {
        val saved = (p(context).getString(KEY_TOOL_ORDER, "") ?: "")
            .split(",").map { it.trim() }.filter { it in SideDeckTools.ALL }.distinct()
        return saved + SideDeckTools.ALL.filter { it !in saved }
    }

    fun setToolOrder(context: Context, order: List<String>) {
        p(context).edit().putString(KEY_TOOL_ORDER, order.joinToString(",")).apply()
    }

    fun hiddenTools(context: Context): Set<String> =
        (p(context).getString(KEY_TOOL_HIDDEN, "") ?: "")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    fun setHiddenTools(context: Context, hidden: Set<String>) {
        p(context).edit().putString(KEY_TOOL_HIDDEN, hidden.joinToString(",")).apply()
    }

    fun visibleTools(context: Context): List<String> {
        val hidden = hiddenTools(context)
        return toolOrder(context).filter { it !in hidden }
    }

    fun folders(context: Context): List<SideDeckFolder> {
        val raw = p(context).getString(KEY_FOLDERS, "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                SideDeckFolder(o.getString("uri"), o.optString("name", "Folder"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveFolders(context: Context, list: List<SideDeckFolder>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("uri", it.uri).put("name", it.name)) }
        p(context).edit().putString(KEY_FOLDERS, arr.toString()).apply()
    }

    fun addFolder(context: Context, uri: Uri, name: String) {
        val list = folders(context)
        if (list.any { it.uri == uri.toString() }) return
        saveFolders(context, list + SideDeckFolder(uri.toString(), name))
    }

    fun removeFolder(context: Context, uriString: String) {
        saveFolders(context, folders(context).filter { it.uri != uriString })
        try {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(uriString), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {}
    }

    /**
     * Stores a folder the user just picked (keeps read access after a restart) and returns its display name.
     */
    fun saveFolderFromPicker(context: Context, treeUri: Uri): String {
        try {
            context.contentResolver.takePersistableUriPermission(
                treeUri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {}
        var name = "Folder"
        try {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
            context.contentResolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (_: Exception) {}
        addFolder(context, treeUri, name)
        return name
    }
}

/** Picks a vibrant background colour from an app icon (used behind the icon while it is held / dragged). */
object SideDeckColors {
    private const val FALLBACK = "#6366F1"

    fun dominantColor(icon: Drawable?): Int {
        if (icon == null) return Color.parseColor(FALLBACK)
        return try {
            val size = 24
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val d = icon.constantState?.newDrawable()?.mutate() ?: icon
            d.setBounds(0, 0, size, size)
            d.draw(canvas)

            var r = 0.0
            var g = 0.0
            var b = 0.0
            var total = 0.0
            val hsv = FloatArray(3)
            val px = IntArray(size * size)
            bmp.getPixels(px, 0, size, 0, 0, size, size)
            for (c in px) {
                if (Color.alpha(c) < 200) continue
                Color.colorToHSV(c, hsv)
                val w = (hsv[1] * hsv[2]).toDouble() + 0.04
                r += Color.red(c) * w
                g += Color.green(c) * w
                b += Color.blue(c) * w
                total += w
            }
            bmp.recycle()
            if (total <= 0.0) return Color.parseColor(FALLBACK)
            val avg = Color.rgb((r / total).toInt(), (g / total).toInt(), (b / total).toInt())
            Color.colorToHSV(avg, hsv)
            hsv[1] = hsv[1].coerceAtLeast(0.40f)
            hsv[2] = hsv[2].coerceIn(0.55f, 0.92f)
            Color.HSVToColor(hsv)
        } catch (_: Exception) {
            Color.parseColor(FALLBACK)
        }
    }
}

/** One photo, video or document shown in the Side Deck viewer. */
class FileItem(
    val key: String,
    val uri: Uri,
    val mime: String,
    val name: String,
    val kind: Int,
    val dateMs: Long,
    val durationMs: Long = 0L,
    val size: Long = 0L,
    val mediaId: Long = -1L
) {
    companion object {
        const val KIND_IMAGE = 0
        const val KIND_VIDEO = 1
        const val KIND_DOC = 2
    }

    val extension: String
        get() {
            val e = name.substringAfterLast('.', "")
            return if (e.isEmpty() || e.length > 5) "FILE" else e.uppercase()
        }
}

object SideDeckFormat {
    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    fun size(bytes: Long): String = when {
        bytes <= 0 -> ""
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1048576.0)
        else -> "%.1f GB".format(bytes / 1073741824.0)
    }

    fun date(ms: Long): String {
        if (ms <= 0) return ""
        return android.text.format.DateUtils.getRelativeTimeSpanString(
            ms, System.currentTimeMillis(), android.text.format.DateUtils.DAY_IN_MILLIS
        ).toString()
    }

    fun extensionColor(ext: String): Int = when (ext.lowercase()) {
        "pdf" -> Color.parseColor("#DC2626")
        "doc", "docx", "odt", "rtf" -> Color.parseColor("#2563EB")
        "xls", "xlsx", "csv", "ods" -> Color.parseColor("#16A34A")
        "ppt", "pptx", "odp" -> Color.parseColor("#EA580C")
        "zip", "rar", "7z", "tar", "gz" -> Color.parseColor("#CA8A04")
        "txt", "md", "log" -> Color.parseColor("#64748B")
        "apk" -> Color.parseColor("#0D9488")
        "mp3", "m4a", "wav", "flac", "ogg", "aac" -> Color.parseColor("#9333EA")
        else -> Color.parseColor("#4F46E5")
    }
}

/** Photos and videos for the Side Deck viewer. */
object SideDeckMedia {
    /**
     * Preview loader. The newest request runs first (last in, first out), so while scrolling fast the tiles you are
     * looking at now load before the ones you already scrolled past. Requests nobody wants any more are skipped.
     */
    private val ioPool: ThreadPoolExecutor = ThreadPoolExecutor(
        3, 3, 30L, TimeUnit.SECONDS,
        object : LinkedBlockingDeque<Runnable>() {
            override fun offer(e: Runnable): Boolean = offerFirst(e)
            override fun add(e: Runnable): Boolean { addFirst(e); return true }
            override fun put(e: Runnable) { putFirst(e) }
        }
    ).apply { allowCoreThreadTimeOut(true) }
    // Bigger cache because previews are sharper now (about 1/6 of the app memory, 24..96 MB).
    private val thumbCache = object : LruCache<String, Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 1024L) / 6L).toInt().coerceIn(24 * 1024, 96 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun hasPermission(context: Context): Boolean {
        fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return if (Build.VERSION.SDK_INT >= 33) {
            granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                (Build.VERSION.SDK_INT >= 34 && granted("android.permission.READ_MEDIA_VISUAL_USER_SELECTED"))
        } else {
            granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    /** Name + size of a file. Two entries with the same signature are the same photo or video. */
    fun signature(name: String, size: Long): String = name.lowercase() + "|" + size

    /**
     * Signatures of every photo and video that MediaStore already lists. Files from the folders the user added
     * that are in this set already show up as normal photo / video tiles, so they are not shown a second time.
     * Light query (two columns only). Call from a background thread.
     */
    fun allSignatures(context: Context): HashSet<String> {
        val out = HashSet<String>()
        try {
            val uri = MediaStore.Files.getContentUri("external")
            val projection = arrayOf(MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.SIZE)
            val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"
            val args = arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
            )
            context.contentResolver.query(uri, projection, selection, args, null)?.use { c ->
                while (c.moveToNext()) {
                    val n = c.getString(0) ?: continue
                    out.add(signature(n, c.getLong(1)))
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** Newest photos and videos first. Call from a background thread. */
    fun query(context: Context, offset: Int, limit: Int, includeVideos: Boolean = true): List<FileItem> {
        val out = ArrayList<FileItem>()
        try {
            val uri = MediaStore.Files.getContentUri("external")
            val cols = ArrayList<String>().apply {
                add(MediaStore.Files.FileColumns._ID)
                add(MediaStore.Files.FileColumns.MEDIA_TYPE)
                add(MediaStore.Files.FileColumns.MIME_TYPE)
                add(MediaStore.Files.FileColumns.DISPLAY_NAME)
                add(MediaStore.Files.FileColumns.DATE_ADDED)
                add(MediaStore.Files.FileColumns.SIZE)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(MediaStore.MediaColumns.DURATION)
            }
            val projection = cols.toTypedArray()
            val selection = if (includeVideos) {
                "${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"
            } else {
                "${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"
            }
            val args = if (includeVideos) arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
            ) else arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString())
            val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val bundle = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Files.FileColumns.DATE_ADDED))
                    putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
                    putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                    putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
                }
                context.contentResolver.query(uri, projection, bundle, null)
            } else {
                context.contentResolver.query(
                    uri, projection, selection, args,
                    "${MediaStore.Files.FileColumns.DATE_ADDED} DESC LIMIT $limit OFFSET $offset"
                )
            }
            cursor?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val typeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val mimeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_ADDED)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val durCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.MediaColumns.DURATION) else -1
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val video = c.getInt(typeCol) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val mime = c.getString(mimeCol) ?: if (video) "video/*" else "image/*"
                    out.add(
                        FileItem(
                            key = (if (video) "v" else "i") + id,
                            uri = ContentUris.withAppendedId(base, id),
                            mime = mime,
                            name = c.getString(nameCol) ?: "",
                            kind = if (video) FileItem.KIND_VIDEO else FileItem.KIND_IMAGE,
                            dateMs = c.getLong(dateCol) * 1000L,
                            durationMs = if (durCol >= 0) c.getLong(durCol) else 0L,
                            size = c.getLong(sizeCol),
                            mediaId = id
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** Previews are decoded at this multiple of the tile size so they stay sharp on high-density screens. */
    private const val QUALITY = 1.4f

    /**
     * Loads a sharp preview on a background thread and delivers it on the main thread.
     * Works for photos, videos and for image / video / PDF files that live in a picked folder.
     */
    fun loadThumb(
        context: Context, handler: Handler, item: FileItem, w: Int, h: Int,
        stillWanted: () -> Boolean = { true },
        onLoaded: (Bitmap?) -> Unit
    ) {
        val tw = (w * QUALITY).toInt().coerceAtLeast(64)
        val th = (h * QUALITY).toInt().coerceAtLeast(64)
        val key = item.key + "_" + tw
        thumbCache.get(key)?.let { onLoaded(it); return }
        ioPool.execute {
            // the user already scrolled this tile away or closed the deck: do not waste time on it
            if (!stillWanted()) { handler.post { onLoaded(null) }; return@execute }
            val bmp: Bitmap? = try {
                if (item.kind == FileItem.KIND_DOC) loadDocThumb(context, item, tw, th) else loadMediaThumb(context, item, tw, th)
            } catch (_: Throwable) {
                null
            }
            if (bmp != null) thumbCache.put(key, bmp)
            handler.post { onLoaded(bmp) }
        }
    }

    private fun loadMediaThumb(context: Context, item: FileItem, tw: Int, th: Int): Bitmap? {
        // Photos: decode the real picture at the wanted size (the system thumbnail is small and blurry when enlarged).
        if (item.kind == FileItem.KIND_IMAGE) {
            decodeImage(context, item.uri, tw, th)?.let { return it }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return context.contentResolver.loadThumbnail(item.uri, Size(tw, th), null)
        }
        @Suppress("DEPRECATION")
        return if (item.kind == FileItem.KIND_VIDEO) {
            MediaStore.Video.Thumbnails.getThumbnail(context.contentResolver, item.mediaId, MediaStore.Video.Thumbnails.MINI_KIND, null)
        } else {
            MediaStore.Images.Thumbnails.getThumbnail(context.contentResolver, item.mediaId, MediaStore.Images.Thumbnails.MINI_KIND, null)
        }
    }

    private fun loadDocThumb(context: Context, item: FileItem, tw: Int, th: Int): Bitmap? {
        val mime = item.mime
        return when {
            mime.startsWith("image/") ->
                decodeImage(context, item.uri, tw, th) ?: providerThumb(context, item, tw, th)
            mime.startsWith("video/") ->
                providerThumb(context, item, tw, th) ?: videoFrame(context, item.uri, tw, th)
            mime == "application/pdf" ->
                providerThumb(context, item, tw, th) ?: pdfFirstPage(context, item.uri, tw)
            else -> null
        }
    }

    private fun providerThumb(context: Context, item: FileItem, tw: Int, th: Int): Bitmap? = try {
        DocumentsContract.getDocumentThumbnail(context.contentResolver, item.uri, Point(tw, th), null)
    } catch (_: Throwable) {
        null
    }

    /** Decodes a picture so that it covers tw x th (the ImageView then centre-crops it). */
    private fun decodeImage(context: Context, uri: Uri, tw: Int, th: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
            android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                val ow = info.size.width
                val oh = info.size.height
                val scale = maxOf(tw / ow.toFloat(), th / oh.toFloat()).coerceAtMost(1f)
                if (scale < 1f) decoder.setTargetSize((ow * scale).toInt().coerceAtLeast(1), (oh * scale).toInt().coerceAtLeast(1))
            }
        } else {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= tw && bounds.outHeight / (sample * 2) >= th) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
        }
    } catch (_: Throwable) {
        null
    }

    private fun videoFrame(context: Context, uri: Uri, tw: Int, th: Int): Bitmap? {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            val frame = r.getFrameAtTime(1_000_000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(0L)
            if (frame != null && frame.width > tw * 2) {
                val s = tw.toFloat() / frame.width
                Bitmap.createScaledBitmap(frame, tw, (frame.height * s).toInt().coerceAtLeast(1), true)
            } else frame
        } catch (_: Throwable) {
            null
        } finally {
            try { r.release() } catch (_: Throwable) {}
        }
    }

    private fun pdfFirstPage(context: Context, uri: Uri, tw: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return null
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                android.graphics.pdf.PdfRenderer(fd).use { renderer ->
                    if (renderer.pageCount == 0) return@use null
                    renderer.openPage(0).use { page ->
                        val scale = tw.toFloat() / page.width
                        val bmp = Bitmap.createBitmap(tw, (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }
}

/** Files inside the folders the user added for the Files view. */
object SideDeckDocs {
    /** Newest first. Call from a background thread. */
    fun list(context: Context, folder: SideDeckFolder, maxItems: Int = 300, maxDepth: Int = 2): List<FileItem> {
        val out = ArrayList<FileItem>()
        val treeUri = try { Uri.parse(folder.uri) } catch (_: Exception) { return out }
        val cr = context.contentResolver

        fun walk(docId: String, depth: Int) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val subDirs = ArrayList<String>()
            try {
                cr.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                        DocumentsContract.Document.COLUMN_SIZE
                    ),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext() && out.size < maxItems) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: ""
                        val mime = c.getString(2) ?: "application/octet-stream"
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (depth < maxDepth) subDirs.add(id)
                        } else {
                            out.add(
                                FileItem(
                                    key = "d" + folder.uri.hashCode() + "_" + id,
                                    uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
                                    mime = mime,
                                    name = name,
                                    kind = FileItem.KIND_DOC,
                                    dateMs = c.getLong(3),
                                    size = c.getLong(4)
                                )
                            )
                        }
                    }
                }
            } catch (_: Exception) {
            }
            subDirs.forEach { if (out.size < maxItems) walk(it, depth + 1) }
        }

        try {
            walk(DocumentsContract.getTreeDocumentId(treeUri), 0)
        } catch (_: Exception) {
        }
        return out.sortedByDescending { it.dateMs }
    }
}
