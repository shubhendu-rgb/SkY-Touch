package com.example.widget.todo

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import com.example.R
import com.example.TodoInlineEditActivity
import com.example.data.TodoStore
import com.example.widget.SkyWidgetProvider

/**
 * Home-screen to-do widget (the to-do list lives only here, not inside the app).
 *
 *  - No heading and a fully transparent background; every task is a rounded, outlined card, always in white.
 *  - Open tasks first; completed tasks are kept below them, separated by a thin line.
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

        fun isCompact(context: Context, manager: AppWidgetManager, appWidgetId: Int): Boolean {
            val (w, h) = SkyWidgetProvider.sizeDp(context, manager, appWidgetId)
            return w < COMPACT_WIDTH_DP || h < COMPACT_HEIGHT_DP
        }

        private fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, TodoWidgetProvider::class.java))

        /** Rebuilds every placed to-do widget. */
        fun updateAll(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            ids(app).forEach { updateOne(app, manager, it) }
        }

        /** Cheap refresh after the task data changed: only the list is reloaded. */
        fun notifyDataChanged(context: Context) {
            val app = context.applicationContext
            val ids = ids(app)
            if (ids.isEmpty()) return
            AppWidgetManager.getInstance(app).notifyAppWidgetViewDataChanged(ids, R.id.todo_list)
        }

        fun updateOne(context: Context, manager: AppWidgetManager, id: Int) {
            val app = context.applicationContext
            val compact = isCompact(app, manager, id)

            val views = RemoteViews(
                app.packageName,
                if (compact) R.layout.todo_widget_compact else R.layout.todo_widget
            )

            // 1. The scrolling task list
            val serviceIntent = Intent(app, TodoWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                // Unique data so every widget gets its own factory
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.todo_list, serviceIntent)
            views.setEmptyView(R.id.todo_list, R.id.todo_empty)

            // 2. One template for all card taps; each card fills in which task and what to do
            val template = Intent(app, TodoActionReceiver::class.java).setAction(ACTION_ITEM)
            val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            views.setPendingIntentTemplate(
                R.id.todo_list,
                PendingIntent.getBroadcast(app, id, template, PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag)
            )

            // 3. "+ Add task" card: tapping it opens the writing layer over this very card
            val addIntent = Intent(app, TodoInlineEditActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            views.setOnClickPendingIntent(
                R.id.todo_add,
                PendingIntent.getActivity(
                    app, 7_000 + id, addIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

            manager.updateAppWidget(id, views)
            manager.notifyAppWidgetViewDataChanged(id, R.id.todo_list)
        }
    }
}
