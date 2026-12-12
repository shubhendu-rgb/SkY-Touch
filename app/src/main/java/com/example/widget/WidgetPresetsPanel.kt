package com.example.widget

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Width / height of a preset's design, kept in a sane range for previews. */
fun presetAspect(layout: WidgetLayout): Float {
    val r = layout.baseWidthDp / layout.baseHeightDp
    return if (r.isFinite() && r > 0.2f) r else 250f / 110f
}

/** Small preview of a preset's design on a coloured backdrop (so Material You parts and glass look right). */
@Composable
fun PresetPreview(layout: WidgetLayout, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF1F3B63), Color(0xFF6B4E9B), Color(0xFFB4637A))))
    ) {
        WidgetPreviewCanvas(layout, layout.baseWidthDp, layout.baseHeightDp, Modifier.fillMaxSize())
    }
}

fun presetBindingText(p: WidgetPreset): String = when (p.wallpapers.size) {
    0 -> "Not bound to a wallpaper"
    1 -> "Bound to 1 wallpaper"
    else -> "Bound to ${p.wallpapers.size} wallpapers"
}

/** Name + wallpaper binding form, used when a preset is saved and when it is edited. */
@Composable
fun PresetEditDialog(
    title: String,
    confirmLabel: String,
    initialName: String,
    initialWallpapers: List<WallpaperBinding>,
    onDismiss: () -> Unit,
    onConfirm: (String, List<WallpaperBinding>) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var wallpapers by remember { mutableStateOf(initialWallpapers) }
    var showPicker by remember { mutableStateOf(false) }

    if (showPicker) {
        WallpaperBindingPickerDialog(
            initial = wallpapers,
            onDismiss = { showPicker = false },
            onDone = { wallpapers = it; showPicker = false }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(40) },
                    label = { Text("Preset name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Bind to wallpaper (optional)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(
                    "Pick from the home and live wallpapers you added in the Wallpaper section. When one of them is set " +
                        "(auto change, gesture or tile), your widgets switch to this preset by themselves.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                wallpapers.forEach { w ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (w.type == WidgetPresetStore.TYPE_LIVE) Icons.Default.Movie else Icons.Default.Image,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            w.name.ifBlank { "Wallpaper" },
                            Modifier.weight(1f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        IconButton(onClick = { wallpapers = wallpapers - w }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Remove", modifier = Modifier.size(16.dp))
                        }
                    }
                }
                OutlinedButton(onClick = { showPicker = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Wallpaper, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (wallpapers.isEmpty()) "Choose from my wallpapers" else "Change selection")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onConfirm(name.trim(), wallpapers) }) {
                Text(confirmLabel)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * "Presets" tab of the widget editor: save the current design as a preset (optionally bound to wallpapers)
 * and replace the widget being edited with any saved preset.
 */
@Composable
fun WidgetPresetsPanel(
    currentLayout: WidgetLayout,
    widthDp: Float,
    heightDp: Float,
    onReplace: (WidgetPreset) -> Unit,
    onRestore: (AutoSavedDesign) -> Unit
) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val presets = remember(refresh) { WidgetPresetStore.list(context) }
    var showCreate by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<WidgetPreset?>(null) }
    var deleting by remember { mutableStateOf<WidgetPreset?>(null) }
    var overwriting by remember { mutableStateOf<WidgetPreset?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val autosaved = remember(refresh) { WidgetPresetStore.autosaved(context) }
    var keeping by remember { mutableStateOf<AutoSavedDesign?>(null) }

    fun designNow() = currentLayout.copy(baseWidthDp = widthDp, baseHeightDp = heightDp)

    // The design on screen is auto-saved before anything replaces it, so it never gets lost.
    fun replaceWith(p: WidgetPreset) {
        WidgetPresetStore.autosave(context, designNow(), "Before \"${p.name}\"")
        refresh++
        onReplace(p)
    }

    fun restore(d: AutoSavedDesign) {
        WidgetPresetStore.autosave(context, designNow(), "Before restoring an older design")
        refresh++
        onRestore(d)
    }

    Text("Widget presets", fontWeight = FontWeight.SemiBold)
    Text(
        "Save designs and swap them in one tap, no need to remove and add the widget again. " +
            "Presets can also change from a notch gesture, or follow a wallpaper.",
        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Button(onClick = { showCreate = true }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Save this design as preset")
    }

    if (presets.isEmpty()) {
        Text("No presets yet.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    presets.forEach { p ->
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            presetBindingText(p), fontSize = 11.sp,
                            color = if (p.wallpapers.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.primary
                        )
                    }
                    Box {
                        IconButton(onClick = { menuFor = p.id }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More")
                        }
                        DropdownMenu(expanded = menuFor == p.id, onDismissRequest = { menuFor = null }) {
                            DropdownMenuItem(
                                text = { Text("Rename / bind wallpaper") },
                                onClick = { menuFor = null; editing = p }
                            )
                            DropdownMenuItem(
                                text = { Text("Overwrite with current design") },
                                onClick = { menuFor = null; overwriting = p }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete") },
                                onClick = { menuFor = null; deleting = p }
                            )
                        }
                    }
                }
                val ratio = presetAspect(p.layout)
                PresetPreview(
                    p.layout,
                    Modifier.fillMaxWidth((ratio / 2.2f).coerceIn(0.4f, 1f)).aspectRatio(ratio)
                )
                FilledTonalButton(onClick = { replaceWith(p) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Replace widget with this preset")
                }
            }
        }
    }

    if (autosaved.isNotEmpty()) {
        Text("Auto-saved designs", fontWeight = FontWeight.SemiBold)
        Text(
            "When a preset replaces your widget (here, from a gesture or from a wallpaper), the old design is saved " +
                "here automatically. Restore it any time, or keep it as a preset.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        autosaved.forEach { d ->
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Saved " + android.text.format.DateUtils.getRelativeTimeSpanString(
                                    d.savedAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS
                                ),
                                fontWeight = FontWeight.SemiBold, fontSize = 14.sp
                            )
                            if (d.reason.isNotBlank()) {
                                Text(
                                    d.reason, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(onClick = {
                            WidgetPresetStore.deleteAutosaved(context, d.id)
                            refresh++
                        }) { Icon(Icons.Default.Delete, contentDescription = "Delete auto-saved design") }
                    }
                    val ratio = presetAspect(d.layout)
                    PresetPreview(
                        d.layout,
                        Modifier.fillMaxWidth((ratio / 2.2f).coerceIn(0.4f, 1f)).aspectRatio(ratio)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { restore(d) }, modifier = Modifier.weight(1f)) { Text("Restore") }
                        OutlinedButton(onClick = { keeping = d }, modifier = Modifier.weight(1f)) { Text("Keep as preset") }
                    }
                }
            }
        }
    }

    keeping?.let { d ->
        PresetEditDialog(
            title = "Keep as preset",
            confirmLabel = "Save",
            initialName = "Saved design",
            initialWallpapers = emptyList(),
            onDismiss = { keeping = null },
            onConfirm = { name, wallpapers ->
                WidgetPresetStore.keepAutosavedAsPreset(context, d.id, name, wallpapers)
                keeping = null
                refresh++
                Toast.makeText(context, "Preset \"$name\" saved", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showCreate) {
        PresetEditDialog(
            title = "Save as preset",
            confirmLabel = "Save",
            initialName = "Preset ${presets.size + 1}",
            initialWallpapers = emptyList(),
            onDismiss = { showCreate = false },
            onConfirm = { name, wallpapers ->
                WidgetPresetStore.create(context, name, designNow(), wallpapers)
                showCreate = false
                refresh++
                Toast.makeText(context, "Preset \"$name\" saved", Toast.LENGTH_SHORT).show()
            }
        )
    }

    editing?.let { p ->
        PresetEditDialog(
            title = "Edit preset",
            confirmLabel = "Done",
            initialName = p.name,
            initialWallpapers = p.wallpapers,
            onDismiss = { editing = null },
            onConfirm = { name, wallpapers ->
                WidgetPresetStore.update(context, p.id) { it.copy(name = name, wallpapers = wallpapers) }
                editing = null
                refresh++
            }
        )
    }

    overwriting?.let { p ->
        AlertDialog(
            onDismissRequest = { overwriting = null },
            title = { Text("Overwrite \"${p.name}\"?") },
            text = { Text("The preset will take the design you see in the preview now.") },
            confirmButton = {
                TextButton(onClick = {
                    WidgetPresetStore.update(context, p.id) { it.copy(layout = designNow()) }
                    overwriting = null
                    refresh++
                }) { Text("Overwrite") }
            },
            dismissButton = { TextButton(onClick = { overwriting = null }) { Text("Cancel") } }
        )
    }

    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${p.name}\"?") },
            text = { Text("Widgets already using this design keep it. Only the saved preset is removed.") },
            confirmButton = {
                TextButton(onClick = {
                    WidgetPresetStore.delete(context, p.id)
                    deleting = null
                    refresh++
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
}

/** Content of the notch / tap action picker: "Next", "Previous" and one row per preset, by name. */
@Composable
fun WidgetPresetPickerContent(
    currentAction: String,
    currentExtra: String?,
    onPick: (extra: String, label: String) -> Unit
) {
    val context = LocalContext.current
    val presets = remember { WidgetPresetStore.list(context) }
    val isCurrent = currentAction == "WIDGET_PRESET"

    @Composable
    fun PickRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
        val shape = RoundedCornerShape(12.dp)
        Row(
            Modifier.fillMaxWidth().clip(shape)
                .background(
                    if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                )
                .border(
                    1.dp,
                    if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    shape
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Widgets, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (selected) Icon(Icons.Default.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Choose the widget preset this gesture switches your widgets to.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        PickRow(
            "Next preset", "Goes through your presets one by one",
            isCurrent && currentExtra == WidgetPresetStore.NEXT
        ) { onPick(WidgetPresetStore.NEXT, "Next widget preset") }
        PickRow(
            "Previous preset", "Goes back one preset",
            isCurrent && currentExtra == WidgetPresetStore.PREVIOUS
        ) { onPick(WidgetPresetStore.PREVIOUS, "Previous widget preset") }
        HorizontalDivider()
        if (presets.isEmpty()) {
            Text(
                "No presets yet. Open the widget editor, go to the Presets tab and save one.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        presets.forEach { p ->
            PickRow(p.name, presetBindingText(p), isCurrent && currentExtra == p.id) {
                onPick(p.id, "Widget preset: ${p.name}")
            }
        }
    }
}
