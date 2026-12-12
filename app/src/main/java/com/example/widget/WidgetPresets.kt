package com.example.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

/**
 * A wallpaper a preset is bound to. The [uri] is matched first; [name] + [size] is a fallback so the
 * binding still works when the same picture reaches the wallpaper changer through a different URI
 * (for example picked as a single file here, but found inside a folder by the changer).
 */
@Serializable
data class WallpaperBinding(
    val uri: String,
    val name: String = "",
    val size: Long = -1L,
    /** [WidgetPresetStore.TYPE_IMAGE] (a home wallpaper picture) or [WidgetPresetStore.TYPE_LIVE] (a live wallpaper). */
    val type: String = "IMAGE"
)

/** A saved widget design that can be swapped onto widgets in one step. */
@Serializable
data class WidgetPreset(
    val id: String = UUID.randomUUID().toString().take(10),
    val name: String,
    val layout: WidgetLayout,
    /** Wallpapers that switch the widgets to this preset when SkY Touch sets them on the home screen. */
    val wallpapers: List<WallpaperBinding> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
)

/** A widget design that was saved automatically right before something replaced it. */
@Serializable
data class AutoSavedDesign(
    val id: String = UUID.randomUUID().toString().take(10),
    val layout: WidgetLayout,
    /** What replaced it, e.g. `Before "Preset 2"`. */
    val reason: String = "",
    val savedAt: Long = System.currentTimeMillis()
)

/**
 * Stores widget presets and applies them.
 *
 * Applying a preset copies its design onto the widget (the widget keeps its own size), so the widget never
 * has to be removed and added again. A wallpaper can be bound to a preset when the preset is made; when the
 * wallpaper changer sets that wallpaper on the home screen, [onWallpaperApplied] switches the widgets.
 */
object WidgetPresetStore {
    private const val TAG = "WidgetPresetStore"
    private const val PREFS = "sky_widget_presets"
    private const val KEY_LIST = "presets"
    private const val KEY_LAST = "last_applied"
    private const val KEY_AUTO = "autosaved"
    private const val MAX_AUTOSAVED = 12

    /** Special values of the notch action's extra value, next to a preset id. */
    const val NEXT = "NEXT"
    const val PREVIOUS = "PREVIOUS"

    const val TYPE_IMAGE = "IMAGE"
    const val TYPE_LIVE = "LIVE"

    // Wallpaper changes can come from the main thread (Quick Settings tile), so live matching runs off it.
    private val background = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val listSerializer = ListSerializer(WidgetPreset.serializer())
    private val autoSerializer = ListSerializer(AutoSavedDesign.serializer())
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ───────────── storage ─────────────

    private fun readLocked(context: Context): List<WidgetPreset> {
        val raw = prefs(context).getString(KEY_LIST, null) ?: return emptyList()
        return runCatching { WidgetJson.decodeFromString(listSerializer, raw) }.getOrDefault(emptyList())
    }

    private fun writeLocked(context: Context, presets: List<WidgetPreset>) {
        prefs(context).edit().putString(KEY_LIST, WidgetJson.encodeToString(listSerializer, presets)).apply()
    }

    fun list(context: Context): List<WidgetPreset> = synchronized(lock) { readLocked(context) }

    fun get(context: Context, id: String?): WidgetPreset? =
        if (id == null) null else list(context).firstOrNull { it.id == id }

    fun lastApplied(context: Context): String? = prefs(context).getString(KEY_LAST, null)

    /** Saves a new preset. A wallpaper can only belong to one preset, so bindings are moved here from any other. */
    fun create(context: Context, name: String, layout: WidgetLayout, wallpapers: List<WallpaperBinding>): WidgetPreset {
        val preset = WidgetPreset(
            name = name.trim().ifBlank { "Preset" },
            layout = layout,
            wallpapers = wallpapers.distinctBy { it.uri }
        )
        synchronized(lock) {
            val others = stripClaimed(readLocked(context), preset.wallpapers, exceptId = preset.id)
            writeLocked(context, others + preset)
        }
        return preset
    }

    fun update(context: Context, id: String, transform: (WidgetPreset) -> WidgetPreset) {
        synchronized(lock) {
            val all = readLocked(context)
            val old = all.firstOrNull { it.id == id } ?: return
            val changed = transform(old).copy(id = id)
            val stripped = stripClaimed(all, changed.wallpapers, exceptId = id)
            writeLocked(context, stripped.map { if (it.id == id) changed else it })
        }
    }

    fun delete(context: Context, id: String) {
        synchronized(lock) {
            writeLocked(context, readLocked(context).filterNot { it.id == id })
        }
        if (lastApplied(context) == id) prefs(context).edit().remove(KEY_LAST).apply()
    }

    /** Image files used by presets, so unused-image cleanup never deletes a preset's pictures. */
    fun referencedImages(context: Context): Set<String> {
        val out = HashSet<String>()
        list(context).forEach { p ->
            p.layout.components.forEach { if (it.image.isNotBlank()) out.add(it.image) }
        }
        autosaved(context).forEach { d ->
            d.layout.components.forEach { if (it.image.isNotBlank()) out.add(it.image) }
        }
        return out
    }

    private fun stripClaimed(
        presets: List<WidgetPreset>,
        claims: List<WallpaperBinding>,
        exceptId: String
    ): List<WidgetPreset> {
        if (claims.isEmpty()) return presets
        return presets.map { p ->
            if (p.id == exceptId) p
            else p.copy(wallpapers = p.wallpapers.filterNot { b -> claims.any { sameWallpaper(b, it) } })
        }
    }

    // ───────────── applying ─────────────

    private fun pushLayout(app: Context, preset: WidgetPreset, widgetId: Int) {
        writeLayout(app, preset.layout, widgetId, "Before \"${preset.name}\"")
    }

    /**
     * Puts [layout] on the widget. The design that is on the widget right now is auto-saved first,
     * so a replaced design can always be brought back.
     * The widget keeps its own base size; everything else (parts, colours, actions) comes from [layout].
     */
    private fun writeLayout(app: Context, layout: WidgetLayout, widgetId: Int, reason: String) {
        val current = WidgetStore.load(app, widgetId)
        autosave(app, current, reason)
        WidgetStore.save(
            app, widgetId,
            layout.copy(baseWidthDp = current.baseWidthDp, baseHeightDp = current.baseHeightDp)
        )
        SkyWidgetProvider.updateOne(app, widgetId)
    }

    // ───────────── auto-saved designs ─────────────

    private fun readAutoLocked(context: Context): List<AutoSavedDesign> {
        val raw = prefs(context).getString(KEY_AUTO, null) ?: return emptyList()
        return runCatching { WidgetJson.decodeFromString(autoSerializer, raw) }.getOrDefault(emptyList())
    }

    private fun writeAutoLocked(context: Context, items: List<AutoSavedDesign>) {
        prefs(context).edit().putString(KEY_AUTO, WidgetJson.encodeToString(autoSerializer, items)).apply()
    }

    /** Same look, whatever size the widget has. */
    private fun sameDesign(a: WidgetLayout, b: WidgetLayout): Boolean =
        a.copy(baseWidthDp = 0f, baseHeightDp = 0f) == b.copy(baseWidthDp = 0f, baseHeightDp = 0f)

    /** Newest first. */
    fun autosaved(context: Context): List<AutoSavedDesign> = synchronized(lock) { readAutoLocked(context) }

    /**
     * Keeps a copy of [layout] before it gets replaced. Designs that are already saved (as a preset or as an
     * earlier auto-save) are not saved twice. Only the newest [MAX_AUTOSAVED] are kept.
     */
    fun autosave(context: Context, layout: WidgetLayout, reason: String) {
        val app = context.applicationContext
        synchronized(lock) {
            if (readLocked(app).any { sameDesign(it.layout, layout) }) return
            val history = readAutoLocked(app)
            if (history.any { sameDesign(it.layout, layout) }) return
            val entry = AutoSavedDesign(layout = layout, reason = reason)
            writeAutoLocked(app, (listOf(entry) + history).take(MAX_AUTOSAVED))
        }
    }

    fun deleteAutosaved(context: Context, id: String) {
        synchronized(lock) {
            writeAutoLocked(context, readAutoLocked(context).filterNot { it.id == id })
        }
    }

    /** Turns an auto-saved design into a normal preset (it leaves the auto-saved list). */
    fun keepAutosavedAsPreset(
        context: Context,
        id: String,
        name: String,
        wallpapers: List<WallpaperBinding> = emptyList()
    ): WidgetPreset? {
        val design = synchronized(lock) {
            val history = readAutoLocked(context)
            val found = history.firstOrNull { it.id == id } ?: return null
            writeAutoLocked(context, history.filterNot { it.id == id })
            found
        }
        return create(context, name, design.layout, wallpapers)
    }

    /** Brings an auto-saved design back on one placed widget (the design it replaces is auto-saved in turn). */
    fun applyAutosavedToWidget(context: Context, autoId: String, widgetId: Int): Boolean {
        val app = context.applicationContext
        val design = autosaved(app).firstOrNull { it.id == autoId } ?: return false
        writeLayout(app, design.layout, widgetId, "Before restoring an older design")
        return true
    }

    /** Replaces one placed widget with the preset. */
    fun applyToWidget(context: Context, presetId: String, widgetId: Int): Boolean {
        val app = context.applicationContext
        val preset = get(app, presetId) ?: return false
        pushLayout(app, preset, widgetId)
        prefs(app).edit().putString(KEY_LAST, preset.id).apply()
        return true
    }

    /** Replaces every placed SkY Touch widget with the preset. False if there is no such preset or no widget. */
    fun applyToAll(context: Context, presetId: String): Boolean {
        val app = context.applicationContext
        val preset = get(app, presetId) ?: return false
        val manager = AppWidgetManager.getInstance(app)
        val ids = manager.getAppWidgetIds(ComponentName(app, SkyWidgetProvider::class.java))
        if (ids.isEmpty()) return false
        ids.forEach { pushLayout(app, preset, it) }
        prefs(app).edit().putString(KEY_LAST, preset.id).apply()
        return true
    }

    /**
     * The notch / widget-tap action. [extra] is a preset id, [NEXT] or [PREVIOUS].
     * Shows the name of the preset that was switched to.
     */
    fun applyAction(context: Context, extra: String?): Boolean {
        val app = context.applicationContext
        val presets = list(app)
        if (presets.isEmpty()) {
            toast(app, "No widget presets yet. Save one in the widget editor (Presets tab).")
            return false
        }
        val target: WidgetPreset = when (extra) {
            NEXT, PREVIOUS -> {
                val idx = presets.indexOfFirst { it.id == lastApplied(app) }
                if (extra == NEXT) presets[(idx + 1).mod(presets.size)]
                else presets[if (idx < 0) presets.lastIndex else (idx - 1).mod(presets.size)]
            }
            else -> presets.firstOrNull { it.id == extra } ?: run {
                toast(app, "That widget preset no longer exists")
                return false
            }
        }
        if (!applyToAll(app, target.id)) {
            toast(app, "Add a SkY Touch widget to your home screen first")
            return false
        }
        toast(app, "Widget preset: ${target.name}")
        return true
    }

    // ───────────── wallpaper binding ─────────────

    /** Reads the file name and size of a picked wallpaper so the binding survives a different URI. */
    fun bindingFor(context: Context, uri: Uri): WallpaperBinding {
        val (name, size) = describe(context, uri)
        return WallpaperBinding(uri.toString(), name ?: "", size ?: -1L)
    }

    private fun describe(context: Context, uri: Uri): Pair<String?, Long?> {
        return try {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
            )?.use { c ->
                if (!c.moveToFirst()) return@use Pair<String?, Long?>(null, null)
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                val n = if (ni >= 0 && !c.isNull(ni)) c.getString(ni) else null
                val s = if (si >= 0 && !c.isNull(si)) c.getLong(si) else null
                Pair<String?, Long?>(n, s)
            } ?: Pair<String?, Long?>(null, null)
        } catch (_: Throwable) {
            Pair<String?, Long?>(null, null)
        }
    }

    private fun sameWallpaper(a: WallpaperBinding, b: WallpaperBinding): Boolean {
        if (a.type != b.type) return false
        if (a.uri == b.uri) return true
        // Pictures can reach the changer through another URI, so fall back to file name + size.
        return a.type == TYPE_IMAGE && a.name.isNotBlank() && a.size > 0 && a.name == b.name && a.size == b.size
    }

    /** Stable key of a live wallpaper (its media file, or the id of a built-in preset). */
    fun liveUri(config: com.example.service.wallpaper.LiveWallpaperConfig): String =
        "live:" + (config.mediaPath ?: config.id)

    fun liveBinding(config: com.example.service.wallpaper.LiveWallpaperConfig): WallpaperBinding =
        WallpaperBinding(uri = liveUri(config), name = config.title, type = TYPE_LIVE)

    /**
     * Called by the wallpaper changer right after it sets [uri] on the home screen.
     * If a preset is bound to that wallpaper, every widget switches to it. Never throws.
     */
    fun onWallpaperApplied(context: Context, uri: Uri) {
        try {
            val app = context.applicationContext
            val bound = list(app).filter { it.wallpapers.isNotEmpty() }
            if (bound.isEmpty()) return
            applyBound(app, bound, bindingFor(app, uri))
        } catch (e: Throwable) {
            Log.w(TAG, "Could not switch widget preset for wallpaper: ${e.message}")
        }
    }

    /**
     * Called when the active live wallpaper changes (gesture, Quick Settings tile, auto change or the Live tab).
     * Runs in the background and never throws.
     */
    fun onLiveWallpaperChanged(context: Context, config: com.example.service.wallpaper.LiveWallpaperConfig) {
        val app = context.applicationContext
        val applied = liveBinding(config)
        background.execute {
            try {
                val bound = list(app).filter { it.wallpapers.isNotEmpty() }
                if (bound.isNotEmpty()) applyBound(app, bound, applied)
            } catch (e: Throwable) {
                Log.w(TAG, "Could not switch widget preset for live wallpaper: ${e.message}")
            }
        }
    }

    private fun applyBound(app: Context, bound: List<WidgetPreset>, applied: WallpaperBinding) {
        val match = bound.firstOrNull { p -> p.wallpapers.any { sameWallpaper(it, applied) } } ?: return
        if (applyToAll(app, match.id)) {
            Log.i(TAG, "Wallpaper ${applied.name.ifBlank { applied.uri }} switched widgets to preset '${match.name}'")
        }
    }

    private fun toast(context: Context, message: String) {
        main.post { Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show() }
    }
}
