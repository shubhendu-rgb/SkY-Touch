package com.example.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.util.DriveAuth
import com.example.util.DriveAuthResult
import com.example.util.DriveBackupManager
import com.example.util.DriveBackupManager.Outcome
import com.example.util.DriveBackupManager.PeekResult
import com.example.util.DriveBackupManager.RestoreOutcome
import kotlinx.coroutines.launch

private enum class DriveAction { ENABLE, BACKUP, RESTORE }

/**
 * "Google Drive backup" card on the Backup & Restore screen: on/off switch, Back up now, Restore.
 * While it is on, changes to any setting are uploaded automatically a few seconds later (see DriveBackupManager).
 */
@Composable
fun DriveBackupCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by DriveBackupManager.state.collectAsState()

    var working by remember { mutableStateOf(false) }
    var awaiting by rememberSaveable { mutableStateOf<DriveAction?>(null) }   // waiting for the Google permission screen
    var resume by remember { mutableStateOf<DriveAction?>(null) }              // permission given, continue with this
    var foundOnEnable by remember { mutableStateOf<DriveBackupManager.RemoteInfo?>(null) }
    var enableEmail by remember { mutableStateOf<String?>(null) }
    var restoreConfirm by remember { mutableStateOf<DriveBackupManager.RemoteInfo?>(null) }
    var showRestart by remember { mutableStateOf(false) }

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    fun report(outcome: Outcome) {
        when (outcome) {
            is Outcome.Uploaded -> toast("Settings backed up to Google Drive")
            is Outcome.Unchanged, is Outcome.Skipped -> toast("Google Drive backup is already up to date")
            is Outcome.Retry -> toast(outcome.message)
            is Outcome.NeedsAttention -> toast(outcome.message)
        }
    }

    // Restores, then asks for a restart. [undoEnableOnFailure] switches the backup back off when it was just
    // switched on for this restore, so a failed restore can never be followed by an upload that overwrites Drive.
    suspend fun doRestore(undoEnableOnFailure: Boolean) {
        working = true
        try {
            when (val r = DriveBackupManager.restore(context)) {
                is RestoreOutcome.Done -> showRestart = true
                is RestoreOutcome.NothingOnDrive -> {
                    if (undoEnableOnFailure) DriveBackupManager.disable(context)
                    toast("There is no backup on your Google Drive yet.")
                }
                is RestoreOutcome.Failed -> {
                    if (undoEnableOnFailure) DriveBackupManager.disable(context)
                    toast(r.message)
                }
            }
        } finally {
            working = false
        }
    }

    suspend fun perform(action: DriveAction, token: DriveAuthResult.Token) {
        when (action) {
            DriveAction.ENABLE -> when (val remote = DriveBackupManager.peekRemote(context)) {
                is PeekResult.Error -> toast(remote.message)
                is PeekResult.None -> {
                    DriveBackupManager.enable(context, token.email)
                    report(DriveBackupManager.backupNow(context, force = true))
                }
                is PeekResult.Found -> if (remote.info.madeByThisPhone) {
                    // The newest backup is this phone's own (switch was just turned off and on again): nothing to ask.
                    DriveBackupManager.enable(context, token.email)
                    report(DriveBackupManager.backupNow(context, force = true))
                } else {
                    // Never overwrite a backup from another phone without asking (typical on a new phone).
                    enableEmail = token.email
                    foundOnEnable = remote.info
                }
            }
            DriveAction.BACKUP -> report(DriveBackupManager.backupNow(context, force = true))
            DriveAction.RESTORE -> when (val remote = DriveBackupManager.peekRemote(context)) {
                is PeekResult.Error -> toast(remote.message)
                is PeekResult.None -> toast("There is no backup on your Google Drive yet.")
                is PeekResult.Found -> restoreConfirm = remote.info
            }
        }
    }

    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val action = awaiting
        awaiting = null
        if (result.resultCode == Activity.RESULT_OK && action != null) {
            resume = action
        } else {
            working = false
            toast("Google Drive access was not allowed.")
        }
    }

    suspend fun start(action: DriveAction) {
        working = true
        val auth = DriveAuth.authorize(context)
        if (auth is DriveAuthResult.NeedsConsent) {
            awaiting = action
            consentLauncher.launch(IntentSenderRequest.Builder(auth.pendingIntent).build())
            return // `working` stays on until the permission screen comes back
        }
        try {
            when (auth) {
                is DriveAuthResult.Token -> perform(action, auth)
                is DriveAuthResult.Failed -> toast(auth.message)
                is DriveAuthResult.NeedsConsent -> Unit
            }
        } finally {
            working = false
        }
    }

    LaunchedEffect(resume) {
        val action = resume
        if (action != null) {
            resume = null
            start(action)
        }
    }

    val busy = working || st.busy

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("drive_backup_card")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CloudUpload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Google Drive backup",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (st.enabled) "On: changes are saved automatically" else "Off",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = st.enabled,
                    enabled = !busy,
                    onCheckedChange = { on ->
                        if (on) scope.launch { start(DriveAction.ENABLE) } else DriveBackupManager.disable(context)
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Keeps a copy of all your SkY Touch settings (notch, side deck, to-do lists, notes, widgets, " +
                    "equalizer, wallpaper rules and more) in your own Google Drive. About ${DriveBackupManager.DEBOUNCE_SECONDS} " +
                    "seconds after you change anything, it is saved again (needs internet). The copy sits in a hidden " +
                    "app folder that only SkY Touch can open. Photos and videos are not uploaded.",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
            )

            if (st.enabled) {
                Spacer(modifier = Modifier.height(12.dp))
                if (!st.email.isNullOrBlank()) {
                    Text(
                        text = "Account: ${st.email}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    text = if (st.lastBackupAt > 0L) {
                        "Last backup: " + DateUtils.getRelativeTimeSpanString(
                            st.lastBackupAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
                        )
                    } else {
                        "No backup uploaded yet"
                    },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (st.status.isNotBlank()) {
                    Text(
                        text = st.status,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = if (st.statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (busy) {
                Spacer(modifier = Modifier.height(12.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Spacer(modifier = Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (st.enabled) {
                    Button(
                        onClick = { scope.launch { start(DriveAction.BACKUP) } },
                        enabled = !busy,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Back up now", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
                OutlinedButton(
                    onClick = { scope.launch { start(DriveAction.RESTORE) } },
                    enabled = !busy,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Restore", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }
    }

    // A backup already exists on this Google account (new phone / reinstall): ask before anything is overwritten.
    foundOnEnable?.let { info ->
        AlertDialog(
            onDismissRequest = { foundOnEnable = null },
            title = { Text("Backup found on Google Drive") },
            text = {
                Text(
                    "This Google account already has a SkY Touch backup (${describe(context, info)}).\n\n" +
                        "Restore it onto this phone, or replace it with this phone's current settings?"
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    Button(onClick = {
                        foundOnEnable = null
                        scope.launch {
                            DriveBackupManager.enable(context, enableEmail)
                            doRestore(undoEnableOnFailure = true)
                        }
                    }) { Text("Restore it") }
                    TextButton(onClick = {
                        foundOnEnable = null
                        scope.launch {
                            working = true
                            try {
                                DriveBackupManager.enable(context, enableEmail)
                                report(DriveBackupManager.backupNow(context, force = true))
                            } finally {
                                working = false
                            }
                        }
                    }) { Text("Replace with this phone") }
                    TextButton(onClick = { foundOnEnable = null }) { Text("Cancel") }
                }
            }
        )
    }

    restoreConfirm?.let { info ->
        AlertDialog(
            onDismissRequest = { restoreConfirm = null },
            title = { Text("Restore from Google Drive?") },
            text = {
                Text(
                    "Backup from ${describe(context, info)}.\n\n" +
                        "Your current settings on this phone will be replaced by the ones in this backup, " +
                        "and the app will restart."
                )
            },
            confirmButton = {
                Button(onClick = {
                    restoreConfirm = null
                    scope.launch { doRestore(undoEnableOnFailure = false) }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { restoreConfirm = null }) { Text("Cancel") } }
        )
    }

    if (showRestart) {
        AlertDialog(
            onDismissRequest = { },
            title = { Text("Restart Required") },
            text = { Text("Settings restored from Google Drive. The app needs to restart to apply them.") },
            confirmButton = {
                Button(onClick = {
                    showRestart = false
                    restartApp(context)
                }) { Text("Restart Now") }
            }
        )
    }
}

private fun describe(context: Context, info: DriveBackupManager.RemoteInfo): String {
    val whenText = if (info.createdAt > 0L) {
        DateUtils.formatDateTime(
            context, info.createdAt,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
        )
    } else {
        "unknown date"
    }
    return if (info.device.isNullOrBlank()) whenText else "$whenText, ${info.device}"
}

private fun restartApp(context: Context) {
    val component = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component ?: return
    context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        .edit().putBoolean("just_restored_backup", true).commit()
    context.startActivity(Intent.makeRestartActivityTask(component))
    Runtime.getRuntime().exit(0)
}
