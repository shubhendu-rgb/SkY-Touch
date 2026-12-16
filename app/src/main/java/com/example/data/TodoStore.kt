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

/** Everything one to-do widget shows: its open tasks (newest first), its completed tasks and its heading. */
data class TodoList(
    val active: List<TodoTask> = emptyList(),
    val done: List<TodoTask> = emptyList(),
    val heading: String = ""
) {
    val hasTasks: Boolean get() = active.isNotEmpty() || done.isNotEmpty()
}

/**
 * One line of the to-do history (the "To-do History" screen in the app). Every task ever added on any to-do
 * widget gets one entry, which is updated when the task is renamed, completed, brought back or deleted.
 */
data class TodoHistoryEntry(
    val id: String,
    val title: String,
    val createdAt: Long,
    val completedAt: Long = 0L,
    val deletedAt: Long = 0L,
    val widgetId: Int = 0,
    val heading: String = ""
) {
    enum class Status { OPEN, DONE, DELETED }

    val status: Status
        get() = when {
            completedAt > 0L -> Status.DONE
            deletedAt > 0L -> Status.DELETED
            else -> Status.OPEN
        }

    /** The newest thing that happened to the task; the history is sorted and grouped by this. */
    val lastEventAt: Long get() = maxOf(createdAt, completedAt, deletedAt)
}

/**
 * Storage for the home-screen to-do widgets (SharedPreferences, so no database migration is needed).
 *
 * Every widget you place has its OWN list: tasks, completed tasks and heading are kept per widget id, so a new
 * widget always starts empty. For every widget two lists are kept:
 *  - open tasks, newest first.
 *  - completed tasks, most recently completed first. The widget always shows them below the open tasks.
 *
 * On top of that a separate history log remembers every task ever added (see [TodoHistoryEntry]), also after it
 * was completed or deleted, so the app can show it.
 */
object TodoStore {
    private const val PREFS = "sky_todo_prefs"

    // Older versions kept one single list for all widgets; it is handed to the first widget that asks (see below).
    private const val KEY_LEGACY_ACTIVE = "active"
    private const val KEY_LEGACY_DONE = "done"

    private const val KEY_WIDGETS = "widget_ids"
    private const val KEY_HISTORY = "history"
    private const val KEY_SOUND = "sound_enabled"
    private const val KEY_HAPTIC = "haptic_enabled"

    const val MAX_ACTIVE = 200
    const val MAX_DONE = 300
    const val MAX_TITLE = 200
    const val MAX_HEADING = 60
    const val MAX_HISTORY = 1500

    private val lists = HashMap<Int, TodoList>()

    private val _history = MutableStateFlow<List<TodoHistoryEntry>>(emptyList())

    /** The full to-do history, newest entries first. */
    val history: StateFlow<List<TodoHistoryEntry>> = _history.asStateFlow()

    private var loaded = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        val p = prefs(context)
        decodeIds(p.getString(KEY_WIDGETS, null)).forEach { id ->
            lists[id] = TodoList(
                active = decode(p.getString("active_$id", null)),
                done = decode(p.getString("done_$id", null)),
                heading = p.getString("heading_$id", "").orEmpty()
            )
        }
        _history.value = decodeHistory(p.getString(KEY_HISTORY, null))
        loaded = true
    }

    // ---------------------------------------------------------------- feedback settings (no UI, on by default)

    fun soundEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_SOUND, true)

    fun hapticEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_HAPTIC, true)

    // ---------------------------------------------------------------- reading

    /** The lists and heading of one widget. Never null: a widget without tasks gets an empty list. */
    @Synchronized
    fun snapshot(context: Context, widgetId: Int): TodoList {
        init(context)
        claimLegacyLocked(context, widgetId)
        return lists[widgetId] ?: TodoList()
    }

    @Synchronized
    fun heading(context: Context, widgetId: Int): String = snapshot(context, widgetId).heading

    /** The task with this id, open or completed, from any widget. */
    @Synchronized
    fun find(context: Context, id: String): TodoTask? {
        init(context)
        val (_, list) = locate(id) ?: return null
        return list.active.firstOrNull { it.id == id } ?: list.done.firstOrNull { it.id == id }
    }

    /** The widget a task belongs to, or null when the task does not exist. */
    @Synchronized
    fun widgetIdOf(context: Context, id: String): Int? {
        init(context)
        return locate(id)?.first
    }

    // ---------------------------------------------------------------- tasks

    /** Adds a task at the top of this widget's open list. Returns false when the text is blank or the list is full. */
    @Synchronized
    fun add(context: Context, widgetId: Int, title: String): Boolean {
        init(context)
        claimLegacyLocked(context, widgetId)
        val clean = clean(title, MAX_TITLE)
        val current = lists[widgetId] ?: TodoList()
        if (clean.isEmpty() || current.active.size >= MAX_ACTIVE) return false
        val task = TodoTask(title = clean)
        persistList(context, widgetId, current.copy(active = listOf(task) + current.active))
        upsertHistory(context, task, widgetId, current.heading) { it }
        return true
    }

    /** Changes the text of a task (open or completed). Blank text is ignored. Returns true if it changed. */
    @Synchronized
    fun rename(context: Context, id: String, title: String): Boolean {
        init(context)
        val clean = clean(title, MAX_TITLE)
        if (clean.isEmpty()) return false
        val (widgetId, list) = locate(id) ?: return false
        var changed = false
        fun List<TodoTask>.renamed() = map {
            if (it.id == id && it.title != clean) { changed = true; it.copy(title = clean) } else it
        }
        val updated = list.copy(active = list.active.renamed(), done = list.done.renamed())
        if (!changed) return false
        persistList(context, widgetId, updated)
        val task = updated.active.firstOrNull { it.id == id } ?: updated.done.first { it.id == id }
        upsertHistory(context, task, widgetId, list.heading) { it.copy(title = clean) }
        return true
    }

    /**
     * Marks a task as finished and moves it to the completed list (shown below the open tasks).
     * Returns the completed task, or null when it was not found (for example a double tap on the widget).
     */
    @Synchronized
    fun complete(context: Context, id: String): TodoTask? {
        init(context)
        val (widgetId, list) = locate(id) ?: return null
        val task = list.active.firstOrNull { it.id == id } ?: return null
        val finished = task.copy(completedAt = System.currentTimeMillis())
        persistList(
            context, widgetId,
            list.copy(
                active = list.active.filter { it.id != id },
                done = (listOf(finished) + list.done).take(MAX_DONE)
            )
        )
        upsertHistory(context, task, widgetId, list.heading) {
            it.copy(completedAt = finished.completedAt, deletedAt = 0L)
        }
        return finished
    }

    /** Moves a completed task back to the top of its widget's open list. */
    @Synchronized
    fun restore(context: Context, id: String) {
        init(context)
        val (widgetId, list) = locate(id) ?: return
        val task = list.done.firstOrNull { it.id == id } ?: return
        if (list.active.size >= MAX_ACTIVE) return
        val reopened = task.copy(completedAt = 0L)
        persistList(
            context, widgetId,
            list.copy(
                active = listOf(reopened) + list.active,
                done = list.done.filter { it.id != id }
            )
        )
        upsertHistory(context, reopened, widgetId, list.heading) { it.copy(completedAt = 0L, deletedAt = 0L) }
    }

    /** Deletes a task from the widget. It stays in the history. */
    @Synchronized
    fun delete(context: Context, id: String) {
        init(context)
        val (widgetId, list) = locate(id) ?: return
        val task = list.active.firstOrNull { it.id == id } ?: list.done.firstOrNull { it.id == id } ?: return
        persistList(
            context, widgetId,
            list.copy(
                active = list.active.filter { it.id != id },
                done = list.done.filter { it.id != id }
            )
        )
        upsertHistory(context, task, widgetId, list.heading) { it.copy(deletedAt = System.currentTimeMillis()) }
    }

    // ---------------------------------------------------------------- heading (per widget)

    /** Sets the heading shown on top of one widget. Blank text removes the heading. */
    @Synchronized
    fun setHeading(context: Context, widgetId: Int, heading: String) {
        init(context)
        claimLegacyLocked(context, widgetId)
        val clean = clean(heading, MAX_HEADING)
        val current = lists[widgetId] ?: TodoList()
        if (current.heading == clean) return
        persistList(context, widgetId, current.copy(heading = clean), fullRefresh = true)
        // the history shows which widget (heading) a task was written on
        if (_history.value.any { it.widgetId == widgetId }) {
            saveHistory(context, _history.value.map { if (it.widgetId == widgetId) it.copy(heading = clean) else it })
        }
    }

    // ---------------------------------------------------------------- widget lifecycle

    /** The widget was removed from the home screen: its tasks go away, the history keeps them. */
    @Synchronized
    fun onWidgetDeleted(context: Context, widgetId: Int) {
        init(context)
        val removed = lists.remove(widgetId) ?: return
        val now = System.currentTimeMillis()
        val openIds = removed.active.map { it.id }.toSet()
        if (openIds.isNotEmpty()) {
            saveHistory(
                context,
                _history.value.map { if (it.id in openIds) it.copy(deletedAt = now) else it }
            )
        }
        prefs(context).edit()
            .putString(KEY_WIDGETS, encodeIds(lists.keys))
            .remove("active_$widgetId")
            .remove("done_$widgetId")
            .remove("heading_$widgetId")
            .apply()
    }

    // ---------------------------------------------------------------- history

    /**
     * Removes finished and deleted tasks from the history. Tasks that are still on a widget stay, so the
     * history never loses track of something you can still see on the home screen.
     */
    @Synchronized
    fun clearHistory(context: Context) {
        init(context)
        val live = lists.values.flatMap { l -> (l.active + l.done).map { it.id } }.toSet()
        saveHistory(context, _history.value.filter { it.id in live })
    }

    // ---------------------------------------------------------------- internals

    private fun locate(taskId: String): Pair<Int, TodoList>? =
        lists.entries
            .firstOrNull { e -> e.value.active.any { it.id == taskId } || e.value.done.any { it.id == taskId } }
            ?.let { it.key to it.value }

    /**
     * Older versions had ONE list shared by every widget. The first widget that asks after the update takes
     * those tasks over (so nothing is lost); every other widget, and every widget added later, starts empty.
     */
    private fun claimLegacyLocked(context: Context, widgetId: Int) {
        if (lists.containsKey(widgetId)) return
        val p = prefs(context)
        if (!p.contains(KEY_LEGACY_ACTIVE) && !p.contains(KEY_LEGACY_DONE)) return
        val active = decode(p.getString(KEY_LEGACY_ACTIVE, null))
        val done = decode(p.getString(KEY_LEGACY_DONE, null))
        p.edit().remove(KEY_LEGACY_ACTIVE).remove(KEY_LEGACY_DONE).apply()
        if (active.isEmpty() && done.isEmpty()) return

        // Put the old tasks in the history too
        val known = _history.value.map { it.id }.toSet()
        val seeded = (active + done).filter { it.id !in known }.map {
            TodoHistoryEntry(
                id = it.id, title = it.title, createdAt = it.createdAt,
                completedAt = it.completedAt, widgetId = widgetId
            )
        }
        if (seeded.isNotEmpty()) saveHistory(context, seeded + _history.value)
        persistList(context, widgetId, TodoList(active = active, done = done))
    }

    private fun clean(text: String, max: Int) = text.trim().replace(Regex("\\s+"), " ").take(max)

    private fun persistList(context: Context, widgetId: Int, list: TodoList, fullRefresh: Boolean = false) {
        lists[widgetId] = list
        prefs(context).edit()
            .putString(KEY_WIDGETS, encodeIds(lists.keys))
            .putString("active_$widgetId", encode(list.active))
            .putString("done_$widgetId", encode(list.done))
            .putString("heading_$widgetId", list.heading)
            .apply()
        if (fullRefresh) TodoWidgetProvider.refreshAll(context, widgetId)
        else TodoWidgetProvider.refreshData(context, widgetId)
    }

    /** Updates the history entry of [task] (or creates it when it is missing) and saves the history. */
    private fun upsertHistory(
        context: Context,
        task: TodoTask,
        widgetId: Int,
        heading: String,
        change: (TodoHistoryEntry) -> TodoHistoryEntry
    ) {
        val current = _history.value
        val index = current.indexOfFirst { it.id == task.id }
        val updated = if (index >= 0) {
            current.toMutableList().also { it[index] = change(it[index]) }
        } else {
            val fresh = TodoHistoryEntry(
                id = task.id, title = task.title, createdAt = task.createdAt,
                completedAt = task.completedAt, widgetId = widgetId, heading = heading
            )
            listOf(change(fresh)) + current
        }
        saveHistory(context, updated.take(MAX_HISTORY))
    }

    private fun saveHistory(context: Context, list: List<TodoHistoryEntry>) {
        _history.value = list
        prefs(context).edit().putString(KEY_HISTORY, encodeHistory(list)).apply()
    }

    private fun encodeIds(ids: Collection<Int>): String {
        val arr = JSONArray()
        ids.sorted().forEach { arr.put(it) }
        return arr.toString()
    }

    private fun decodeIds(json: String?): List<Int> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { arr.getInt(it) }
        } catch (_: Exception) {
            emptyList()
        }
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

    private fun encodeHistory(list: List<TodoHistoryEntry>): String {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("title", it.title)
                    .put("created", it.createdAt)
                    .put("completed", it.completedAt)
                    .put("deleted", it.deletedAt)
                    .put("widget", it.widgetId)
                    .put("heading", it.heading)
            )
        }
        return arr.toString()
    }

    private fun decodeHistory(json: String?): List<TodoHistoryEntry> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id")
                val title = o.optString("title").trim()
                if (id.isBlank() || title.isEmpty()) null
                else TodoHistoryEntry(
                    id = id,
                    title = title,
                    createdAt = o.optLong("created", 0L),
                    completedAt = o.optLong("completed", 0L),
                    deletedAt = o.optLong("deleted", 0L),
                    widgetId = o.optInt("widget", 0),
                    heading = o.optString("heading", "")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
