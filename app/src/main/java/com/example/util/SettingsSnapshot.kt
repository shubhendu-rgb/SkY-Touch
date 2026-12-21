package com.example.util

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.AppDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Turns ALL of the app's settings into one JSON text (for Google Drive) and puts such a text back.
 *
 * Included:
 *  - the settings tables of the database (notch, gestures, side deck, OTP, text assistant + snippets, wallpaper
 *    configs, auto click), and
 *  - every SharedPreferences file that holds user choices (notes, to-do lists and history, widgets, equalizer,
 *    wallpaper rules, island skin, quiet hours, game mode, theme, ...).
 *
 * Left out on purpose: detected OTP codes (private history), gesture usage statistics, wallpaper rotation
 * counters, update-notification state, and the like. Your photos/videos themselves are not uploaded: only
 * settings are, so folder links that point to this phone's storage may need to be picked again on a new phone.
 *
 * The output is deterministic (sorted), so [Built.hash] only changes when a real setting changed.
 */
object SettingsSnapshot {
    private const val TAG = "SettingsSnapshot"
    const val FORMAT = 2

    /** Database tables that are backed up, parents before children. */
    val DB_TABLES = listOf(
        "notch_config",
        "gesture_actions",
        "side_deck_config",
        "code_detection_config",
        "text_assistant_config",
        "text_snippets",
        "wallpaper_config",
        "autoclick_config",
        "autoclick_points"
    )

    /** SharedPreferences files that are backed up. Anything not listed here is never read or written. */
    val PREF_FILES = listOf(
        "app_prefs",
        "theme_prefs",
        "excluded_apps_prefs",
        "quiet_hours_prefs",
        "game_mode_prefs",
        "dynamic_notch_prefs",
        "dynamic_notch_behavior_prefs",
        "dynamic_island_skin_prefs",
        "quick_notes_prefs",
        "notch_areas_prefs",
        "side_deck_extra_prefs",
        "sky_todo_prefs",
        "sky_widget_presets",
        "sky_widget_engine",
        "equalizer_prefs",
        "wallpaper_rules_prefs",
        "wallpaper_auto_rule_prefs",
        "default_wallpaper_prefs",
        "sky_live_wallpaper_prefs",
        "static_image_edits"
    )

    /** Keys that are runtime state, not settings: they never go to Drive and never trigger a backup. */
    private val NEVER_KEYS = setOf(
        "just_restored_backup",
        "live_last_auto_change_time"
    )

    /** A null key happens when a whole file is cleared, which counts as a change. */
    fun isTrackedKey(@Suppress("UNUSED_PARAMETER") prefName: String, key: String?): Boolean =
        key == null || key !in NEVER_KEYS

    data class Built(val json: String, val hash: String)
    data class ApplyResult(val ok: Boolean, val message: String)

    // ---------------------------------------------------------------- build

    fun build(context: Context): Built {
        val app = context.applicationContext
        val sql = AppDatabase.getDatabase(app).openHelper.readableDatabase

        val dbJson = JSONObject()
        for (table in DB_TABLES) {
            try {
                dbJson.put(table, dumpTable(sql, table))
            } catch (e: Exception) {
                Log.w(TAG, "Skipping table $table: ${e.message}")
            }
        }

        val prefsJson = JSONObject()
        for (name in PREF_FILES) {
            val dumped = dumpPrefs(app, name)
            if (dumped.length() > 0) prefsJson.put(name, dumped)
        }

        // The hash only covers real content, never the timestamp or device name.
        val hash = sha256(dbJson.toString() + "|" + prefsJson.toString())

        val versionName = try {
            app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
        } catch (e: Exception) {
            ""
        }
        val root = JSONObject()
            .put("format", FORMAT)
            .put("createdAt", System.currentTimeMillis())
            .put("appVersion", versionName)
            .put("device", Build.MODEL.orEmpty())
            .put("dbVersion", sql.version)
            .put("db", dbJson)
            .put("prefs", prefsJson)
        return Built(root.toString(), hash)
    }

    private fun dumpTable(db: SupportSQLiteDatabase, table: String): JSONObject {
        val cols = JSONArray()
        val rows = JSONArray()
        db.query("SELECT * FROM `$table` ORDER BY rowid").use { c ->
            for (i in 0 until c.columnCount) cols.put(c.getColumnName(i))
            while (c.moveToNext()) {
                val row = JSONArray()
                for (i in 0 until c.columnCount) {
                    when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> row.put(JSONObject.NULL)
                        Cursor.FIELD_TYPE_INTEGER -> row.put(c.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> {
                            val d = c.getDouble(i)
                            if (d.isNaN() || d.isInfinite()) row.put(JSONObject.NULL) else row.put(d)
                        }
                        Cursor.FIELD_TYPE_BLOB ->
                            row.put(JSONObject().put("b64", Base64.encodeToString(c.getBlob(i), Base64.NO_WRAP)))
                        else -> row.put(c.getString(i))
                    }
                }
                rows.put(row)
            }
        }
        return JSONObject().put("cols", cols).put("rows", rows)
    }

    private fun dumpPrefs(context: Context, name: String): JSONObject {
        val out = JSONObject()
        val all = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
        for (key in all.keys.sorted()) {
            if (!isTrackedKey(name, key)) continue
            val entry = JSONObject()
            when (val v = all[key]) {
                is String -> entry.put("t", "s").put("v", v)
                is Int -> entry.put("t", "i").put("v", v)
                is Long -> entry.put("t", "l").put("v", v)
                is Boolean -> entry.put("t", "b").put("v", v)
                is Float -> {
                    if (v.isNaN() || v.isInfinite()) continue
                    entry.put("t", "f").put("v", v.toDouble())
                }
                is Set<*> -> {
                    val arr = JSONArray()
                    v.filterIsInstance<String>().sorted().forEach { arr.put(it) }
                    entry.put("t", "ss").put("v", arr)
                }
                else -> continue
            }
            out.put(key, entry)
        }
        return out
    }

    // ---------------------------------------------------------------- apply (restore)

    /**
     * Replaces the settings on this phone with the ones in [json]. The app must be restarted afterwards.
     * Each table / preferences file is restored on its own, so one bad part cannot damage the others.
     */
    fun apply(context: Context, json: String): ApplyResult {
        val app = context.applicationContext
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            return ApplyResult(false, "The backup on Google Drive is damaged and could not be read.")
        }
        if (root.optInt("format", 0) != FORMAT) {
            return ApplyResult(false, "The backup on Google Drive is in a format this version of the app does not understand.")
        }

        val sql = AppDatabase.getDatabase(app).openHelper.writableDatabase
        val backupDbVersion = root.optInt("dbVersion", -1)
        if (backupDbVersion > sql.version) {
            return ApplyResult(false, "This backup was made by a newer version of SkY Touch. Update the app first, then restore.")
        }

        val problems = mutableListOf<String>()

        root.optJSONObject("db")?.let { dbJson ->
            for (table in DB_TABLES) {
                val td = dbJson.optJSONObject(table) ?: continue
                try {
                    restoreTable(sql, table, td)
                } catch (e: Exception) {
                    Log.e(TAG, "Could not restore table $table", e)
                    problems += table
                }
            }
        }

        root.optJSONObject("prefs")?.let { prefsJson ->
            for (name in PREF_FILES) {
                val pj = prefsJson.optJSONObject(name) ?: continue
                try {
                    restorePrefs(app, name, pj)
                } catch (e: Exception) {
                    Log.e(TAG, "Could not restore prefs $name", e)
                    problems += name
                }
            }
        }

        return if (problems.isEmpty()) {
            ApplyResult(true, "Settings restored.")
        } else {
            ApplyResult(true, "Settings restored, except: ${problems.joinToString(", ")}.")
        }
    }

    private fun restoreTable(db: SupportSQLiteDatabase, table: String, td: JSONObject) {
        val cols = td.getJSONArray("cols")
        val rows = td.getJSONArray("rows")
        val existing = tableColumns(db, table)

        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM `$table`")
            for (r in 0 until rows.length()) {
                val row = rows.getJSONArray(r)
                val cv = ContentValues()
                for (c in 0 until cols.length()) {
                    val col = cols.getString(c)
                    if (col !in existing) continue
                    putValue(cv, col, row.get(c))
                }
                db.insert(table, SQLiteDatabase.CONFLICT_REPLACE, cv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun tableColumns(db: SupportSQLiteDatabase, table: String): Set<String> {
        val names = HashSet<String>()
        db.query("PRAGMA table_info(`$table`)").use { c ->
            while (c.moveToNext()) names += c.getString(1)
        }
        return names
    }

    private fun putValue(cv: ContentValues, col: String, v: Any?) {
        when (v) {
            null, JSONObject.NULL -> cv.putNull(col)
            is Int -> cv.put(col, v.toLong())
            is Long -> cv.put(col, v)
            is Double -> cv.put(col, v)
            is Boolean -> cv.put(col, if (v) 1L else 0L)
            is String -> cv.put(col, v)
            is JSONObject -> cv.put(col, Base64.decode(v.optString("b64"), Base64.NO_WRAP))
            else -> cv.put(col, v.toString())
        }
    }

    private fun restorePrefs(context: Context, name: String, pj: JSONObject) {
        val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val ed = sp.edit()
        for (key in sp.all.keys) if (isTrackedKey(name, key)) ed.remove(key)

        val keys = pj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!isTrackedKey(name, key)) continue
            val e = pj.optJSONObject(key) ?: continue
            when (e.optString("t")) {
                "s" -> ed.putString(key, e.getString("v"))
                "i" -> ed.putInt(key, e.getInt("v"))
                "l" -> ed.putLong(key, e.getLong("v"))
                "b" -> ed.putBoolean(key, e.getBoolean("v"))
                "f" -> ed.putFloat(key, e.getDouble("v").toFloat())
                "ss" -> {
                    val arr = e.getJSONArray("v")
                    val set = LinkedHashSet<String>()
                    for (i in 0 until arr.length()) set += arr.getString(i)
                    ed.putStringSet(key, set)
                }
            }
        }
        ed.commit()
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
