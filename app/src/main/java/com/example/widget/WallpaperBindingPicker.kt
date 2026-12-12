package com.example.widget

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.service.WallpaperWorker
import com.example.service.wallpaper.LiveMediaType
import com.example.service.wallpaper.LiveWallpaperConfig
import com.example.service.wallpaper.LiveWallpaperManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Lets the user pick wallpapers from what is already added in the Wallpaper section:
 * the Home wallpaper list (images + folder) and the saved / built-in live wallpapers.
 */
@Composable
fun WallpaperBindingPickerDialog(
    initial: List<WallpaperBinding>,
    onDismiss: () -> Unit,
    onDone: (List<WallpaperBinding>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(initial.map { it.uri }.toSet()) }

    val homeUris by produceState<List<Uri>?>(initialValue = null) {
        value = try {
            WallpaperWorker.listHomePoolUris(context)
        } catch (_: Throwable) {
            emptyList()
        }
    }
    val liveList = remember { LiveWallpaperManager.getAvailableWallpapers(context) }

    fun toggle(key: String) {
        selected = if (key in selected) selected - key else selected + key
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose wallpapers") },
        text = {
            Column {
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Home (${homeUris?.size ?: 0})") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Live (${liveList.size})") })
                }
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().height(360.dp)) {
                    if (tab == 0) {
                        val uris = homeUris
                        when {
                            uris == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                            uris.isEmpty() -> Text(
                                "No home wallpapers yet. Add images or a folder in the Wallpaper section, then come back here.",
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.Center)
                            )
                            else -> LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(uris, key = { it.toString() }) { uri ->
                                    val key = uri.toString()
                                    val isSel = key in selected
                                    val shape = RoundedCornerShape(10.dp)
                                    Box(
                                        Modifier.aspectRatio(0.7f).clip(shape)
                                            .border(if (isSel) 3.dp else 0.dp, MaterialTheme.colorScheme.primary, shape)
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable { toggle(key) }
                                    ) {
                                        AsyncImage(
                                            model = uri, contentDescription = null,
                                            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
                                        )
                                        if (isSel) SelectedBadge(Modifier.align(Alignment.TopEnd).padding(4.dp))
                                    }
                                }
                            }
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                            items(liveList, key = { WidgetPresetStore.liveUri(it) }) { cfg ->
                                val key = WidgetPresetStore.liveUri(cfg)
                                val isSel = key in selected
                                val shape = RoundedCornerShape(12.dp)
                                Row(
                                    Modifier.fillMaxWidth().clip(shape)
                                        .border(
                                            if (isSel) 2.dp else 1.dp,
                                            if (isSel) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                            shape
                                        )
                                        .clickable { toggle(key) }
                                        .padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    LiveThumb(cfg, Modifier.size(width = 52.dp, height = 68.dp))
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            cfg.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            liveTypeLabel(cfg), fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Checkbox(checked = isSel, onCheckedChange = { toggle(key) })
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        selected.mapNotNull { key ->
                            initial.firstOrNull { it.uri == key }
                                ?: liveList.firstOrNull { WidgetPresetStore.liveUri(it) == key }
                                    ?.let { WidgetPresetStore.liveBinding(it) }
                                ?: runCatching { WidgetPresetStore.bindingFor(context, Uri.parse(key)) }.getOrNull()
                        }
                    }
                    onDone(result)
                }
            }) { Text(if (selected.isEmpty()) "Done" else "Done (${selected.size})") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SelectedBadge(modifier: Modifier) {
    Box(
        modifier.size(22.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Default.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(14.dp))
    }
}

private fun liveTypeLabel(cfg: LiveWallpaperConfig): String = when (cfg.mediaType) {
    LiveMediaType.VIDEO -> "Live video wallpaper"
    LiveMediaType.GIF -> "Live GIF wallpaper"
    else -> "Built-in live wallpaper"
}

@Composable
private fun LiveThumb(cfg: LiveWallpaperConfig, modifier: Modifier) {
    val shape = RoundedCornerShape(8.dp)
    val path = cfg.mediaPath
    val frame by produceState<Bitmap?>(initialValue = null, path, cfg.mediaType) {
        value = if (path != null && cfg.mediaType == LiveMediaType.VIDEO) {
            withContext(Dispatchers.IO) {
                try {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(path)
                        r.getFrameAtTime(0)
                    } finally {
                        r.release()
                    }
                } catch (_: Throwable) {
                    null
                }
            }
        } else null
    }
    Box(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        when {
            path != null && cfg.mediaType == LiveMediaType.GIF -> AsyncImage(
                model = File(path), contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
            )
            frame != null -> Image(
                bitmap = frame!!.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
            )
            path != null -> Icon(Icons.Default.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> Box(
                Modifier.fillMaxSize().background(
                    Brush.linearGradient(
                        when (cfg.mediaType) {
                            LiveMediaType.PRESET_NEBULA -> listOf(Color(0xFF1B1464), Color(0xFF8E2DE2))
                            LiveMediaType.PRESET_MATRIX -> listOf(Color(0xFF001A0A), Color(0xFF00B34A))
                            else -> listOf(Color(0xFF0F2027), Color(0xFF2CD8B0))
                        }
                    )
                ),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.White.copy(alpha = 0.9f))
            }
        }
    }
}
