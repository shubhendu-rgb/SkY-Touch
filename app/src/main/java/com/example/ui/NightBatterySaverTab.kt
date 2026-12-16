package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.util.NightItem
import com.example.util.NightSaver
import com.example.util.QuietHours

/**
 * Whole-app battery saver for sleeping time. The user picks a From / To time (AM/PM).
 * Between those times the parts the user selected are stopped (Side Deck, notch gestures, wallpaper changers,
 * live wallpaper, Auto Click ...); everything comes back by itself at the end time.
 */
@Composable
fun NightBatterySaverTab() {
    val context = LocalContext.current
    // Re-read the "active now" status whenever a setting changes
    var refresh by remember { mutableIntStateOf(0) }
    val activeNow = remember(refresh) { QuietHours.isActiveNow(context, QuietHours.NIGHT_SAVER) }
    val enabled = remember(refresh) { QuietHours.isEnabled(context, QuietHours.NIGHT_SAVER) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 40.dp)
            .testTag("night_battery_saver_screen"),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            "Lowers the battery use of the app while you sleep. Set the time you go to sleep and the time you wake up, then choose what should stop.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )

        Card(
            modifier = Modifier.fillMaxWidth().testTag("card_night_saver"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.BatterySaver, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text("Night Battery Saver", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                }
                QuietHoursControls(
                    key = QuietHours.NIGHT_SAVER,
                    title = "Save battery at night",
                    description = "Active between the two times below, every day.",
                    textColor = MaterialTheme.colorScheme.onSurface,
                    accentColor = MaterialTheme.colorScheme.primary,
                    onChanged = {
                        refresh++
                        com.example.util.NightSaver.sync(context, force = true)
                    }
                )
                if (enabled) {
                    Text(
                        if (activeNow) "Saving battery right now" else "Waiting for sleeping time",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (activeNow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth().testTag("card_night_saver_items"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("What stops at night", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Switch on the parts that should stop while Night Battery Saver is active. Anything you leave off keeps working as normal.",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Remember the choices here so the switches update at once
                val selected = remember {
                    mutableStateMapOf<NightItem, Boolean>().apply {
                        NightItem.values().forEach { put(it, NightSaver.isItemSelected(context, it)) }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val allOn = NightItem.values().all { selected[it] == true }
                    TextButton(onClick = {
                        NightItem.values().forEach {
                            selected[it] = true
                            NightSaver.setItemSelected(context, it, true)
                        }
                        NightSaver.sync(context, force = true)
                    }, enabled = !allOn) { Text("Select all") }
                    val noneOn = NightItem.values().none { selected[it] == true }
                    TextButton(onClick = {
                        NightItem.values().forEach {
                            selected[it] = false
                            NightSaver.setItemSelected(context, it, false)
                        }
                        NightSaver.sync(context, force = true)
                    }, enabled = !noneOn) { Text("Select none") }
                }

                NightItem.values().forEach { item ->
                    val on = selected[item] == true
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("night_item_${item.key}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                            Text(item.description, fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = on,
                            onCheckedChange = { checked ->
                                selected[item] = checked
                                NightSaver.setItemSelected(context, item, checked)
                                // Apply right away: stop it now (inside the window) or bring it back
                                NightSaver.sync(context, force = true)
                            }
                        )
                    }
                }

                Text(
                    "Everything that was stopped restarts at the end time, even if the app is closed. Keep the accessibility service enabled so the overlays can come back.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
