package com.example.widget.todo

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.widget.RemoteViews
import com.example.R
import com.example.TodoInlineEditActivity
import com.example.data.TodoStore
import com.example.widget.SkyWidgetProvider

/**
 * Home-screen to-do widget.
 *
 *  - Every widget you place has its OWN tasks and heading (see [TodoStore]); a new widget starts empty.
 *  - On top there is an "+ Add heading" option. Tap it to write a heading for this widget; tap the heading to change
 *    it (clear the text to remove it again).
 *  - Transparent background, always. (The screen only gets a little dark while you are writing a task.)
 *  - Every task is a rounded, outlined card, always in white. Open tasks first; completed tasks are kept below
 *    them, separated by a thin line.
 *  - Tap the circle on a card to complete it (chime + haptic, the card drops to the completed section) or, on a
 *    completed card, to bring it back.
 *  - Tap the text of a card to edit it, or the "+ Add task" card to write a new one. Both open a transparent layer
 *    with one card of the same design right above the keyboard; see [TodoInlineEditActivity].
 *  - Responsive: the list scrolls and fills whatever size the launcher gives; narrow or short widgets switch to a
 *    compact layout with smaller cards.
 */
class TodoWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        TodoStore.init(context)
        appWidgetIds.forEach { updateOne(context, manager, it) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle
    ) {
        // Called while the user resizes the widget or rotates the phone.
        updateOne(context, manager, appWidgetId)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        // The widget is gone: its tasks leave the home screen (the history in the app keeps them).
        appWidgetIds.forEach { TodoStore.onWidgetDeleted(context, it) }
    }

    companion object {
        const val ACTION_ITEM = "com.skytouch.sk.action.TODO_ITEM"
        const val EXTRA_OP = "todo_op"
        const val EXTRA_TASK_ID = "todo_task_id"
        const val OP_COMPLETE = "complete"
        const val OP_RESTORE = "restore"
        const val OP_EDIT = "edit"

        /** Below this size (dp) the widget uses its compact layout. */
        private const val COMPACT_WIDTH_DP = 170f
        private const val COMPACT_HEIGHT_DP = 100f

        /** Text colour of a card. Outlines are drawn white in res/drawable. */
        const val INK: Int = Color.WHITE

        /** Text colour of a completed card. */
        val INK_DONE: Int = 0x99FFFFFF.toInt()

        /** Colour of the "+ Add heading" option while the widget has no heading. */
        private val HEADING_HINT: Int = 0xB3FFFFFF.toInt()

        fun isCompact(context: Context, manager: AppWidgetManager, appWidgetId: Int): Boolean {
            val (w, h) = SkyWidgetProvider.sizeDp(context, manager, appWidgetId)
            return w < COMPACT_WIDTH_DP || h < COMPACT_HEIGHT_DP
        }

        private fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, TodoWidgetProvider::class.java))

        private fun layoutFor(compact: Boolean) =
            if (compact) R.layout.todo_widget_compact else R.layout.todo_widget

        /** Rebuilds every placed to-do widget. */
        fun updateAll(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            ids(app).forEach { updateOne(app, manager, it) }
        }

        /** Rebuilds one widget completely (used when its heading changed). */
        fun refreshAll(context: Context, widgetId: Int) {
            val app = context.applicationContext
            try {
                updateOne(app, AppWidgetManager.getInstance(app), widgetId)
            } catch (_: Exception) {
                // widget already removed
            }
        }

        /** Cheap refresh after the tasks of ONE widget changed: only the list is reloaded. */
        fun refreshData(context: Context, widgetId: Int) {
            val app = context.applicationContext
            try {
                val manager = AppWidgetManager.getInstance(app)
                if (manager.getAppWidgetInfo(widgetId) == null) return // not placed (any more)
                manager.notifyAppWidgetViewDataChanged(widgetId, R.id.todo_list)
            } catch (_: Exception) {
            }
        }

        fun updateOne(context: Context, manager: AppWidgetManager, id: Int) {
            val app = context.applicationContext
            val compact = isCompact(app, manager, id)
            val list = TodoStore.snapshot(app, id)

            val views = RemoteViews(app.packageName, layoutFor(compact))
            val immutableFlag = PendingIntent.FLAG_IMMUTABLE
            val updateFlag = PendingIntent.FLAG_UPDATE_CURRENT

            // 1. Heading option on top: "+ Add heading", or the heading itself
            if (list.heading.isBlank()) {
                views.setTextViewText(R.id.todo_heading, app.getString(R.string.todo_widget_add_heading))
                views.setTextColor(R.id.todo_heading, HEADING_HINT)
            } else {
                val bold = SpannableString(list.heading)
                bold.setSpan(StyleSpan(Typeface.BOLD), 0, bold.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                views.setTextViewText(R.id.todo_heading, bold)
                views.setTextColor(R.id.todo_heading, INK)
            }
            val headingIntent = TodoInlineEditActivity.intentForHeading(app, id)
                .setData(Uri.parse("skytouch://todo/heading/$id")) // unique per widget
            views.setOnClickPendingIntent(
                R.id.todo_heading,
                PendingIntent.getActivity(app, id, headingIntent, updateFlag or immutableFlag)
            )

            // 2. The scrolling task list
            val serviceIntent = Intent(app, TodoWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                // Unique data so every widget gets its own factory
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.todo_list, serviceIntent)
            views.setEmptyView(R.id.todo_list, R.id.todo_empty)

            // 3. One template for all card taps; each card fills in which task and what to do
            val template = Intent(app, TodoActionReceiver::class.java).setAction(ACTION_ITEM)
            val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            views.setPendingIntentTemplate(
                R.id.todo_list,
                PendingIntent.getBroadcast(app, id, template, updateFlag or mutableFlag)
            )

            // 4. "+ Add task" card: tapping it opens the writing layer over this very card, for THIS widget
            val addIntent = TodoInlineEditActivity.intentFor(app, null, id)
                .setData(Uri.parse("skytouch://todo/add/$id")) // unique per widget
            views.setOnClickPendingIntent(
                R.id.todo_add,
                PendingIntent.getActivity(app, id, addIntent, updateFlag or immutableFlag)
            )

            manager.updateAppWidget(id, views)
            manager.notifyAppWidgetViewDataChanged(id, R.id.todo_list)
        }
    }
}
