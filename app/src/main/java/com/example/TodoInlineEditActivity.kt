package com.example

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.example.data.TodoStore
import com.example.widget.todo.TodoFeedback

/**
 * The writing bar of the to-do widget.
 *
 * Android does not allow a text field or keyboard inside a home-screen widget, so tapping a card (or "+ Add task",
 * or the heading on top) opens this completely transparent, undimmed layer (no dialog, no app screen, the app itself
 * never opens). It shows one card, the same design as the widget cards, sitting right above the keyboard like the
 * input bar of a chat or search app, so what you type is always visible.
 *
 *  - Opened from a task card: edit that task. Opened from "+ Add task": write a new task on THAT widget.
 *    Opened from the heading option: write the heading of THAT widget (empty text removes it).
 *  - Keyboard Done key, tapping outside the card or going back saves and closes.
 *  - On a new task, the + on the left (or the Done key) saves it and keeps the bar open for the next one.
 *  - On an existing task, the circle on the left completes it and the bin on the right deletes it.
 *  - On an existing heading, the bin on the right removes it.
 */
class TodoInlineEditActivity : ComponentActivity() {

    private var taskId: String? = null
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var mode = EditMode.ADD
    private var latestText = ""
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        TodoStore.init(this)

        taskId = intent.getStringExtra(EXTRA_ID)
        widgetId = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val existing = taskId?.let { TodoStore.find(this, it) }
        mode = when {
            intent.getBooleanExtra(EXTRA_HEADING, false) -> EditMode.HEADING
            taskId != null -> EditMode.EDIT
            else -> EditMode.ADD
        }

        // The task vanished in the meantime, or a new task / heading has no widget to go to
        val broken = (mode == EditMode.EDIT && existing == null) ||
            (mode != EditMode.EDIT && widgetId == AppWidgetManager.INVALID_APPWIDGET_ID)
        if (broken) {
            closing = true
            finish()
            return
        }
        // Editing a task: its widget is known from the store
        if (mode == EditMode.EDIT) {
            widgetId = taskId?.let { TodoStore.widgetIdOf(this, it) } ?: widgetId
        }

        val initial = when (mode) {
            EditMode.HEADING -> TodoStore.heading(this, widgetId)
            EditMode.EDIT -> existing?.title.orEmpty()
            EditMode.ADD -> ""
        }
        latestText = initial

        setContent {
            EditLayer(
                mode = mode,
                isDone = (existing?.completedAt ?: 0L) > 0L,
                initial = initial,
                onTextChange = { latestText = it },
                onSubmitAdd = { text -> TodoStore.add(this, widgetId, text) },
                onClose = { finishWith(save = true) },
                onDelete = {
                    closing = true
                    if (mode == EditMode.HEADING) {
                        TodoStore.setHeading(this, widgetId, "")
                    } else {
                        taskId?.let { TodoStore.delete(this, it) }
                    }
                    finish()
                },
                onToggleDone = { wasDone ->
                    val id = taskId
                    if (id != null && !closing) {
                        closing = true
                        TodoStore.rename(this, id, latestText) // keep any text change made so far
                        if (wasDone) TodoStore.restore(this, id)
                        else if (TodoStore.complete(this, id) != null) TodoFeedback.onTaskCompleted(this)
                        finish()
                    }
                }
            )
        }
    }

    private fun finishWith(save: Boolean) {
        if (closing) return
        closing = true
        if (save) {
            when (mode) {
                EditMode.HEADING -> TodoStore.setHeading(this, widgetId, latestText)
                EditMode.ADD -> TodoStore.add(this, widgetId, latestText)
                EditMode.EDIT -> taskId?.let { TodoStore.rename(this, it, latestText) }
            }
        }
        finish()
    }

    override fun onStop() {
        super.onStop()
        // Home button, recents, screen off, ...: keep what was typed and leave
        if (!closing && !isChangingConfigurations) finishWith(save = true)
    }

    companion object {
        private const val EXTRA_ID = "edit_task_id"
        private const val EXTRA_WIDGET_ID = "edit_widget_id"
        private const val EXTRA_HEADING = "edit_heading"

        /**
         * Intent to edit task [taskId], or (when it is null) to write a new task on widget [widgetId].
         * [widgetId] is only needed for a new task; an existing task already knows its widget.
         */
        fun intentFor(
            context: Context,
            taskId: String?,
            widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
        ): Intent =
            Intent(context, TodoInlineEditActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(EXTRA_WIDGET_ID, widgetId)
                .apply { taskId?.let { putExtra(EXTRA_ID, it) } }

        /** Intent to write (or change) the heading of widget [widgetId]. */
        fun intentForHeading(context: Context, widgetId: Int): Intent =
            Intent(context, TodoInlineEditActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(EXTRA_WIDGET_ID, widgetId)
                .putExtra(EXTRA_HEADING, true)
    }
}

/** What the writing bar is used for. */
private enum class EditMode { ADD, EDIT, HEADING }

private val Ink = Color.White
private val Outline = Color(0xE6FFFFFF)
private val Hint = Color(0x99FFFFFF)

/** How dark the screen gets behind the writing bar. 0x4D = 30 %; raise it for darker, lower it for lighter. */
private val ScreenDim = Color(0x4D000000)

@Composable
private fun EditLayer(
    mode: EditMode,
    isDone: Boolean,
    initial: String,
    onTextChange: (String) -> Unit,
    onSubmitAdd: (String) -> Boolean,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    onToggleDone: (wasDone: Boolean) -> Unit
) {
    val isAdd = mode == EditMode.ADD
    val isHeading = mode == EditMode.HEADING
    val density = LocalDensity.current
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    var cardHeightPx by remember { mutableIntStateOf(0) }
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)

    BackHandler { onClose() }

    fun submitAdd() {
        if (onSubmitAdd(text.text)) {
            text = TextFieldValue("")
            onTextChange("")
        }
    }

    // Same measurements as the cards on the widget
    val cardHeightDp = 44.dp
    val leadWidth = 46.dp
    val iconSize = 22.dp
    val textSize = 15.sp

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            // The screen gets a little dark while you write (keyboard open); it clears when the bar closes
            .background(ScreenDim)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClose() }
    ) {
        val screenHeightPx = constraints.maxHeight
        val screenWidthPx = constraints.maxWidth
        val gapPx = with(density) { 10.dp.roundToPx() }
        val sidePx = with(density) { 12.dp.roundToPx() }

        // Pinned right above the keyboard (or above the navigation bar while the keyboard is still coming up)
        val left = sidePx
        val widthPx = screenWidthPx - 2 * sidePx
        val bottomEdge = screenHeightPx - maxOf(imeBottomPx, navBottomPx) - gapPx
        val top = (bottomEdge - cardHeightPx).coerceAtLeast(0)

        Row(
            modifier = Modifier
                .offset { IntOffset(left, top) }
                .width(with(density) { widthPx.toDp() })
                .heightIn(min = cardHeightDp)
                .onSizeChanged { cardHeightPx = it.height }
                .border(1.5.dp, Outline, RoundedCornerShape(16.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: "+" saves a new task; the circle completes (or brings back) an existing one.
            // A heading has no icon, only a little space.
            if (isHeading) {
                Box(modifier = Modifier.width(16.dp).heightIn(min = cardHeightDp))
            } else {
                Box(
                    modifier = Modifier
                        .width(leadWidth)
                        .heightIn(min = cardHeightDp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            if (isAdd) submitAdd() else onToggleDone(isDone)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(
                            when {
                                isAdd -> R.drawable.ic_todo_plus
                                isDone -> R.drawable.ic_todo_check
                                else -> R.drawable.ic_todo_circle
                            }
                        ),
                        contentDescription = if (isAdd) "Save task" else if (isDone) "Bring back" else "Mark as done",
                        modifier = Modifier.size(iconSize)
                    )
                }
            }

            BasicTextField(
                value = text,
                onValueChange = {
                    if (it.text.length <= (if (isHeading) TodoStore.MAX_HEADING else TodoStore.MAX_TITLE)) {
                        text = it
                        onTextChange(it.text)
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
                    .padding(end = if (isAdd) 14.dp else 4.dp)
                    .focusRequester(focusRequester),
                textStyle = TextStyle(
                    color = Ink,
                    fontSize = textSize,
                    fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                    shadow = Shadow(Color(0x66000000), Offset(0f, 2f), 6f)
                ),
                cursorBrush = SolidColor(Ink),
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { if (isAdd) submitAdd() else onClose() }),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (text.text.isEmpty()) {
                            when (mode) {
                                EditMode.ADD -> Text("Add task", color = Hint, fontSize = textSize)
                                EditMode.HEADING -> Text("Add heading", color = Hint, fontSize = textSize)
                                EditMode.EDIT -> {}
                            }
                        }
                        inner()
                    }
                }
            )

            // Right (existing tasks, or a heading that is already written): delete / remove
            if (mode == EditMode.EDIT || (isHeading && initial.isNotEmpty())) {
                Box(
                    modifier = Modifier
                        .width(42.dp)
                        .heightIn(min = cardHeightDp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDelete() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = if (isHeading) "Remove heading" else "Delete task",
                        tint = Hint,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}
