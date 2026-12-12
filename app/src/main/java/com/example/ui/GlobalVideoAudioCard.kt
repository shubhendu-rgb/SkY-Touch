package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.service.wallpaper.LiveAudioPolicy

/**
 * Audio settings that apply to EVERY video live wallpaper:
 * a master volume and "auto mute while another app plays sound".
 */
@Composable
fun GlobalVideoAudioCard() {
    val context = LocalContext.current
    var volume by remember { mutableFloatStateOf(LiveAudioPolicy.masterVolume(context)) }
    var autoMute by remember { mutableStateOf(LiveAudioPolicy.isAutoMuteEnabled(context)) }

    Card(
        modifier = Modifier.fillMaxWidth().testTag("card_global_video_audio"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Black.copy(alpha = 0.35f)),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (volume <= 0.001f) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                    contentDescription = null,
                    tint = Color.White
                )
                Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                    Text("Video Wallpaper Volume", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color.White)
                    Text(
                        "Master volume for all video wallpapers. Each wallpaper's own volume is scaled by this.",
                        fontSize = 11.sp,
                        color = Color.White.copy(alpha = 0.7f)
                    )
                }
                Text("${(volume * 100).toInt()}%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
            Slider(
                value = volume,
                onValueChange = {
                    volume = it
                    LiveAudioPolicy.setMasterVolume(context, it) // applied live to the running wallpaper
                },
                valueRange = 0f..1f,
                modifier = Modifier.testTag("slider_master_video_volume")
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto mute when another app plays", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Color.White)
                    Text(
                        "The video wallpaper goes silent while music or video plays in another app, and comes back when it stops.",
                        fontSize = 11.sp,
                        color = Color.White.copy(alpha = 0.7f)
                    )
                }
                Switch(
                    checked = autoMute,
                    onCheckedChange = {
                        autoMute = it
                        LiveAudioPolicy.setAutoMuteEnabled(context, it)
                    },
                    modifier = Modifier.testTag("switch_auto_mute_other_apps")
                )
            }
        }
    }
}
