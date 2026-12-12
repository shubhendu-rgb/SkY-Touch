package com.example.widget.todo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.TodoInlineEditActivity
import com.example.data.TodoStore

/** Receives taps on the task cards of the home-screen to-do widget. */
class TodoActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        TodoStore.init(app)
        val id = intent.getStringExtra(TodoWidgetProvider.EXTRA_TASK_ID)

        when (intent.getStringExtra(TodoWidgetProvider.EXTRA_OP)) {
            TodoWidgetProvider.OP_COMPLETE -> {
                id ?: return
                // Moves the task to the completed section right away and refreshes the widget
                if (TodoStore.complete(app, id) != null) TodoFeedback.onTaskCompleted(app)
            }

            TodoWidgetProvider.OP_RESTORE -> {
                id ?: return
                TodoStore.restore(app, id)
            }

            TodoWidgetProvider.OP_EDIT -> {
                id ?: return
                if (TodoStore.find(app, id) == null) return
                // Open the writing bar (transparent layer, card right above the keyboard) for this task.
                val edit = TodoInlineEditActivity.intentFor(app, id)
                try {
                    app.startActivity(edit)
                } catch (_: Exception) {
                }
            }
        }
    }
}
