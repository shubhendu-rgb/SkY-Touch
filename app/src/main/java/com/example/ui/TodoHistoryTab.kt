package com.example.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.TodoHistoryEntry
import com.example.data.TodoStore
import java.util.Calendar

private enum class HistoryFilter(val label: String) {
    ALL("All"), OPEN("Open"), DONE("Done"), DELETED("Deleted")
}

/**
 * "To-do History": every task ever written on any of the to-do widgets, newest first, grouped by day. Shows which
 * tasks are still open, which are done and which were deleted. The tasks themselves are still managed on the
 * widgets; this screen only shows them.
 */
@Composable
fun TodoHistoryTab() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { TodoStore.init(context) }
    val history by TodoStore.history.collectAsState()

    var filter by remember { mutableStateOf(HistoryFilter.ALL) }
    var confirmClear by remember { mutableStateOf(false) }

    val openCount = history.count { it.status == TodoHistoryEntry.Status.OPEN }
    val doneCount = history.count { it.status == TodoHistoryEntry.Status.DONE }
    val deletedCount = history.count { it.status == TodoHistoryEntry.Status.DELETED }

    val shown = remember(history, filter) {
        history
            .filter {
                when (filter) {
                    HistoryFilter.ALL -> true
                    HistoryFilter.OPEN -> it.status == TodoHistoryEntry.Status.OPEN
                    HistoryFilter.DONE -> it.status == TodoHistoryEntry.Status.DONE
                    HistoryFilter.DELETED -> it.status == TodoHistoryEntry.Status.DELETED
                }
            }
            .sortedByDescending { it.lastEventAt }
    }
    // Group by calendar day, keeping the newest day first
    val grouped = remember(shown) { shown.groupBy { dayStart(it.lastEventAt) } }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${history.size} tasks · $doneCount done · $openCount open",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (doneCount + deletedCount > 0) {
                TextButton(onClick = { confirmClear = true }) { Text("Clear") }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HistoryFilter.values().forEach { f ->
                val count = when (f) {
                    HistoryFilter.ALL -> history.size
                    HistoryFilter.OPEN -> openCount
                    HistoryFilter.DONE -> doneCount
                    HistoryFilter.DELETED -> deletedCount
                }
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    label = { Text("${f.label} ($count)") }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        if (shown.isEmpty()) {
            EmptyHistory(isFiltered = history.isNotEmpty())
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                grouped.forEach { (day, entries) ->
                    item(key = "day_$day") {
                        Text(
                            text = dayLabel(context, day),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                        )
                    }
                    items(entries, key = { it.id }) { entry -> HistoryRow(entry) }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?") },
            text = {
                Text(
                    "Done and deleted tasks are removed from this list. Tasks that are still on a to-do widget " +
                        "stay, and the widgets are not changed."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    TodoStore.clearHistory(context)
                    confirmClear = false
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun EmptyHistory(isFiltered: Boolean) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Filled.History,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (isFiltered) "Nothing here" else "No tasks yet",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (isFiltered) "No tasks match this filter."
            else "Add tasks on the to-do widget on your home screen and they show up here.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun HistoryRow(entry: TodoHistoryEntry) {
    val context = LocalContext.current
    val status = entry.status
    val done = status == TodoHistoryEntry.Status.DONE
    val deleted = status == TodoHistoryEntry.Status.DELETED

    val icon = when (status) {
        TodoHistoryEntry.Status.DONE -> Icons.Filled.CheckCircle
        TodoHistoryEntry.Status.DELETED -> Icons.Filled.Delete
        TodoHistoryEntry.Status.OPEN -> Icons.Filled.RadioButtonUnchecked
    }
    val iconTint = when (status) {
        TodoHistoryEntry.Status.DONE -> Color(0xFF22C55E)
        TodoHistoryEntry.Status.DELETED -> MaterialTheme.colorScheme.outline
        TodoHistoryEntry.Status.OPEN -> MaterialTheme.colorScheme.primary
    }

    val lines = buildList {
        add("Added ${stamp(context, entry.createdAt)}")
        if (done) add("Done ${stamp(context, entry.completedAt)}")
        if (deleted) add("Deleted ${stamp(context, entry.deletedAt)}")
    }.joinToString("  ·  ")

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = status.name, tint = iconTint, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    fontSize = 15.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    textDecoration = if (done) TextDecoration.LineThrough else null,
                    color = if (deleted) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = lines,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (entry.heading.isNotBlank()) {
                    Text(
                        text = entry.heading,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

private fun stamp(context: android.content.Context, ms: Long): String =
    DateUtils.formatDateTime(
        context, ms,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
    )

/** Midnight (local time) of the day [ms] falls on. */
private fun dayStart(ms: Long): Long =
    Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

private fun dayLabel(context: android.content.Context, dayStartMs: Long): String = when {
    DateUtils.isToday(dayStartMs) -> "Today"
    DateUtils.isToday(dayStartMs + DateUtils.DAY_IN_MILLIS) -> "Yesterday"
    else -> DateUtils.formatDateTime(
        context, dayStartMs,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH
    )
}
