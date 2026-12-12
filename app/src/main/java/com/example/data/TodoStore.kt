package com.example.data

import android.content.Context
import com.example.widget.todo.TodoWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One to-do item. [completedAt] is 0 while the task is still open and the completion time (ms) once it is done.
 */
data class TodoTask(
    val id: String = UUID.randomUUID().toString().take(10),
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long = 0L
)

/**
 * Storage for the home-screen to-do widget (SharedPreferences, so no database migration is needed).
 *
 * Two separate lists are kept:
 *  - [active]: open tasks, newest first.
 *  - [done]: completed tasks, most recently completed first. The widget always shows them below the open tasks.
 *
 * The to-do list lives only on the widget; nothing in the main app reads or shows it.
 */
object TodoStore {
    private const val PREFS = "sky_todo_prefs"
    private const val KEY_ACTIVE = "active"
    private const val KEY_DONE = "done"
    private const val KEY_SOUND = "sound_enabled"
    private const val KEY_HAPTIC = "haptic_enabled"

    const val MAX_ACTIVE = 200
    const val MAX_DONE = 300
    const val MAX_TITLE = 200

    private val _active = MutableStateFlow<List<TodoTask>>(emptyList())
    val active: StateFlow<List<TodoTask>> = _active.asStateFlow()

    private val _done = MutableStateFlow<List<TodoTask>>(emptyList())
    val done: StateFlow<List<TodoTask>> = _done.asStateFlow()

    private var loaded = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        val p = prefs(context)
        _active.value = decode(p.getString(KEY_ACTIVE, null))
        _done.value = decode(p.getString(KEY_DONE, null))
        loaded = true
    }

    // ---------------------------------------------------------------- feedback settings (no UI, on by default)

    fun soundEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_SOUND, true)

    fun hapticEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_HAPTIC, true)

    // ---------------------------------------------------------------- tasks

    /** Adds a task at the top of the open list. Returns false when the text is blank or the list is full. */
    @Synchronized
    fun add(context: Context, title: String): Boolean {
        init(context)
        val clean = clean(title)
        if (clean.isEmpty() || _active.value.size >= MAX_ACTIVE) return false
        persist(context, active = listOf(TodoTask(title = clean)) + _active.value, done = _done.value)
        return true
    }

    /** Changes the text of a task (open or completed). Blank text is ignored. Returns true if it changed. */
    @Synchronized
    fun rename(context: Context, id: String, title: String): Boolean {
        init(context)
        val clean = clean(title)
        if (clean.isEmpty()) return false
        var changed = false
        fun List<TodoTask>.renamed() = map {
            if (it.id == id && it.title != clean) { changed = true; it.copy(title = clean) } else it
        }
        val a = _active.value.renamed()
        val d = _done.value.renamed()
        if (changed) persist(context, a, d)
        return changed
    }

    /**
     * Marks a task as finished and moves it to the completed list (shown below the open tasks).
     * Returns the completed task, or null when it was not found (for example a double tap on the widget).
     */
    @Synchronized
    fun complete(context: Context, id: String): TodoTask? {
        init(context)
        val list = _active.value
        val task = list.firstOrNull { it.id == id } ?: return null
        val finished = task.copy(completedAt = System.currentTimeMillis())
        persist(
            context,
            active = list.filter { it.id != id },
            done = (listOf(finished) + _done.value).take(MAX_DONE)
        )
        return finished
    }

    /** Moves a completed task back to the top of the open list. */
    @Synchronized
    fun restore(context: Context, id: String) {
        init(context)
        val task = _done.value.firstOrNull { it.id == id } ?: return
        if (_active.value.size >= MAX_ACTIVE) return
        persist(
            context,
            active = listOf(task.copy(completedAt = 0L)) + _active.value,
            done = _done.value.filter { it.id != id }
        )
    }

    /** Deletes a task from whichever list it is in. */
    @Synchronized
    fun delete(context: Context, id: String) {
        init(context)
        persist(
            context,
            active = _active.value.filter { it.id != id },
            done = _done.value.filter { it.id != id }
        )
    }

    /** The task with this id, open or completed. */
    @Synchronized
    fun find(context: Context, id: String): TodoTask? {
        init(context)
        return _active.value.firstOrNull { it.id == id } ?: _done.value.firstOrNull { it.id == id }
    }

    /** Open and completed tasks read together, so the widget never sees a half-updated state. */
    @Synchronized
    fun snapshot(context: Context): Pair<List<TodoTask>, List<TodoTask>> {
        init(context)
        return _active.value to _done.value
    }

    // ---------------------------------------------------------------- persistence

    private fun clean(title: String) = title.trim().replace(Regex("\\s+"), " ").take(MAX_TITLE)

    private fun persist(context: Context, active: List<TodoTask>, done: List<TodoTask>) {
        _active.value = active
        _done.value = done
        prefs(context).edit()
            .putString(KEY_ACTIVE, encode(active))
            .putString(KEY_DONE, encode(done))
            .apply()
        TodoWidgetProvider.notifyDataChanged(context)
    }

    private fun encode(list: List<TodoTask>): String {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("title", it.title)
                    .put("created", it.createdAt)
                    .put("completed", it.completedAt)
            )
        }
        return arr.toString()
    }

    private fun decode(json: String?): List<TodoTask> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val title = o.optString("title").trim()
                if (title.isEmpty()) null
                else TodoTask(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(10) },
                    title = title,
                    createdAt = o.optLong("created", 0L),
                    completedAt = o.optLong("completed", 0L)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
