package com.example.widget.todo

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.example.R
import com.example.data.TodoStore
import com.example.data.TodoTask

/** Supplies the cards of the to-do widget's list. */
class TodoWidgetService : RemoteViewsService() {

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        TodoRowsFactory(
            applicationContext,
            intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        )
}

/** One line of the widget list: an open card, a completed card, or the thin line between the two sections. */
private sealed class Row {
    data class Open(val task: TodoTask) : Row()
    data class Done(val task: TodoTask) : Row()
    object Separator : Row()
}

private class TodoRowsFactory(
    private val context: Context,
    private val appWidgetId: Int
) : RemoteViewsService.RemoteViewsFactory {

    private var rows: List<Row> = emptyList()
    private var compact = false

    override fun onCreate() {
        TodoStore.init(context)
        reload()
    }

    override fun onDataSetChanged() = reload()

    private fun reload() {
        // Every widget shows only its own tasks
        val list = if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) null
        else TodoStore.snapshot(context, appWidgetId)
        val active = list?.active.orEmpty()
        val done = list?.done.orEmpty()
        // Open tasks first; completed tasks are always kept below them.
        rows = buildList {
            active.forEach { add(Row.Open(it)) }
            if (active.isNotEmpty() && done.isNotEmpty()) add(Row.Separator)
            done.forEach { add(Row.Done(it)) }
        }
        compact = if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) false
        else TodoWidgetProvider.isCompact(context, AppWidgetManager.getInstance(context), appWidgetId)
    }

    override fun onDestroy() {
        rows = emptyList()
    }

    override fun getCount(): Int = rows.size

    override fun getViewAt(position: Int): RemoteViews {
        return when (val row = rows.getOrNull(position)) {
            is Row.Open -> cardView(row.task, done = false)
            is Row.Done -> cardView(row.task, done = true)
            Row.Separator, null -> RemoteViews(context.packageName, R.layout.todo_widget_separator)
        }
    }

    private fun cardView(task: TodoTask, done: Boolean): RemoteViews {
        val layout = if (compact) R.layout.todo_widget_item_compact else R.layout.todo_widget_item
        val views = RemoteViews(context.packageName, layout)

        // Rounded outlined card (a little softer once completed)
        views.setInt(
            R.id.todo_row, "setBackgroundResource",
            if (done) R.drawable.todo_pill_white_dim else R.drawable.todo_pill_white
        )

        val text = task.title
        if (done) {
            val struck = SpannableString(text)
            struck.setSpan(StrikethroughSpan(), 0, struck.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            views.setTextViewText(R.id.todo_text, struck)
            views.setTextColor(R.id.todo_text, TodoWidgetProvider.INK_DONE)
            views.setImageViewResource(R.id.todo_check, R.drawable.ic_todo_check)
        } else {
            views.setTextViewText(R.id.todo_text, text)
            views.setTextColor(R.id.todo_text, TodoWidgetProvider.INK)
            views.setImageViewResource(R.id.todo_check, R.drawable.ic_todo_circle)
        }

        // Taps. The circle completes an open task / brings a completed one back. Anywhere else on the card edits it.
        views.setOnClickFillInIntent(
            R.id.todo_check_area,
            Intent()
                .putExtra(TodoWidgetProvider.EXTRA_OP, if (done) TodoWidgetProvider.OP_RESTORE else TodoWidgetProvider.OP_COMPLETE)
                .putExtra(TodoWidgetProvider.EXTRA_TASK_ID, task.id)
        )
        views.setOnClickFillInIntent(
            R.id.todo_row,
            Intent()
                .putExtra(TodoWidgetProvider.EXTRA_OP, TodoWidgetProvider.OP_EDIT)
                .putExtra(TodoWidgetProvider.EXTRA_TASK_ID, task.id)
        )
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 3

    override fun getItemId(position: Int): Long =
        when (val row = rows.getOrNull(position)) {
            is Row.Open -> row.task.id.hashCode().toLong()
            is Row.Done -> row.task.id.hashCode().toLong()
            else -> -1L - position
        }

    override fun hasStableIds(): Boolean = true
}
