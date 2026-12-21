package com.example.util

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.room.InvalidationTracker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.AppDatabase
import com.example.service.DriveBackupWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Google Drive backup of all SkY Touch settings.
 *
 *  - Off by default. The user turns it on in "Backup & Restore".
 *  - While on, every change to a setting (a database table or any backed-up preferences file) starts a short
 *    countdown ([DEBOUNCE_SECONDS]); more changes restart it, so a burst of changes becomes ONE upload.
 *  - The upload is a WorkManager job that waits for internet and retries by itself.
 *  - If nothing really changed since the last upload (same hash), nothing is uploaded.
 *  - The file lives in the hidden app-data folder of the user's Drive (see [DriveAuth]).
 */
object DriveBackupManager {
    private const val TAG = "DriveBackup"
    private const val PREFS = "drive_backup_prefs" // not part of the backup itself
    private const val K_ENABLED = "enabled"
    private const val K_EMAIL = "email"
    private const val K_LAST_AT = "last_backup_at"
    private const val K_STATUS = "status"
    private const val K_STATUS_ERROR = "status_error"
    private const val K_HASH = "last_hash"
    private const val K_FILE_ID = "file_id"
    private const val K_STAMP = "last_remote_stamp" // createdAt of the newest file this phone uploaded or restored

    const val FILE_NAME = "sky_touch_settings_backup.json"
    const val DEBOUNCE_SECONDS = 30L
    private const val WORK_NAME = "sky_touch_drive_backup"
    private const val WORK_CATCH_UP = "sky_touch_drive_backup_catch_up"

    data class State(
        val enabled: Boolean = false,
        val email: String? = null,
        val lastBackupAt: Long = 0L,
        val status: String = "",
        val statusIsError: Boolean = false,
        val busy: Boolean = false
    )

    sealed class Outcome {
        object Uploaded : Outcome()
        object Unchanged : Outcome()
        object Skipped : Outcome()
        data class Retry(val message: String) : Outcome()
        data class NeedsAttention(val message: String) : Outcome()
    }

    data class RemoteInfo(val createdAt: Long, val device: String?, val madeByThisPhone: Boolean)

    sealed class PeekResult {
        data class Found(val info: RemoteInfo) : PeekResult()
        object None : PeekResult()
        data class Error(val message: String) : PeekResult()
    }

    sealed class RestoreOutcome {
        data class Done(val message: String) : RestoreOutcome()
        object NothingOnDrive : RestoreOutcome()
        data class Failed(val message: String) : RestoreOutcome()
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val mutex = Mutex()

    @Volatile
    private var restoring = false
    private var watching = false
    private val keepAlive = mutableListOf<Any>() // listeners must be held strongly or Android drops them

    // ------------------------------------------------------------------ start-up

    /** Called from [com.example.SkyApp]. Cheap: it only reads a few values and starts watching when enabled. */
    fun init(app: Context) {
        val p = statePrefs(app)
        _state.value = State(
            enabled = p.getBoolean(K_ENABLED, false),
            email = p.getString(K_EMAIL, null),
            lastBackupAt = p.getLong(K_LAST_AT, 0L),
            status = p.getString(K_STATUS, "").orEmpty(),
            statusIsError = p.getBoolean(K_STATUS_ERROR, false)
        )
        if (_state.value.enabled) {
            thread(name = "drive-backup-watch") {
                startWatching(app)
                // Catch-up: covers a change made in the moment before the watcher was ready.
                enqueue(app, WORK_CATCH_UP, 5 * 60L, ExistingWorkPolicy.KEEP)
            }
        }
    }

    @Synchronized
    private fun startWatching(app: Context) {
        if (watching) return
        watching = true
        try {
            for (name in SettingsSnapshot.PREF_FILES) {
                val sp = app.getSharedPreferences(name, Context.MODE_PRIVATE)
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (SettingsSnapshot.isTrackedKey(name, key)) onSettingsChanged(app)
                }
                sp.registerOnSharedPreferenceChangeListener(listener)
                keepAlive += listener
            }
            val observer = object : InvalidationTracker.Observer(SettingsSnapshot.DB_TABLES.toTypedArray()) {
                override fun onInvalidated(tables: Set<String>) {
                    onSettingsChanged(app)
                }
            }
            AppDatabase.getDatabase(app).invalidationTracker.addObserver(observer)
            keepAlive += observer
        } catch (e: Exception) {
            Log.e(TAG, "Could not start watching settings", e)
            watching = false
        }
    }

    private var lastScheduledAt = 0L

    private fun onSettingsChanged(app: Context) {
        if (restoring || !_state.value.enabled) return
        // A slider being dragged can change a setting dozens of times a second. The job already waits
        // DEBOUNCE_SECONDS, so re-scheduling more than once every 2 seconds adds nothing.
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (now - lastScheduledAt < 2_000L) return
            lastScheduledAt = now
        }
        enqueue(app, WORK_NAME, DEBOUNCE_SECONDS, ExistingWorkPolicy.REPLACE)
    }

    private fun enqueue(app: Context, name: String, delaySeconds: Long, policy: ExistingWorkPolicy) {
        try {
            val request = OneTimeWorkRequestBuilder<DriveBackupWorker>()
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(app).enqueueUniqueWork(name, policy, request)
        } catch (e: Exception) {
            Log.e(TAG, "Could not schedule backup", e)
        }
    }

    // ------------------------------------------------------------------ on / off

    /** Turns the backup on for the signed-in account. Call [backupNow] (force) or [restore] right after. */
    fun enable(context: Context, email: String?) {
        val app = context.applicationContext
        statePrefs(app).edit()
            .putBoolean(K_ENABLED, true)
            .putString(K_EMAIL, email)
            .remove(K_HASH) // a different account may be used now
            .remove(K_FILE_ID)
            .commit()
        _state.value = _state.value.copy(enabled = true, email = email, status = "", statusIsError = false)
        thread(name = "drive-backup-watch") { startWatching(app) }
    }

    fun disable(context: Context) {
        val app = context.applicationContext
        statePrefs(app).edit().putBoolean(K_ENABLED, false).commit()
        _state.value = _state.value.copy(enabled = false, busy = false)
        try {
            WorkManager.getInstance(app).cancelUniqueWork(WORK_NAME)
            WorkManager.getInstance(app).cancelUniqueWork(WORK_CATCH_UP)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ backup

    /**
     * Uploads the settings now. [force] uploads even when nothing changed since the last upload (used by the
     * "Back up now" button and the first upload).
     */
    suspend fun backupNow(context: Context, force: Boolean): Outcome = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        mutex.withLock {
            if (!_state.value.enabled) return@withLock Outcome.Skipped
            setBusy(true)
            try {
                val p = statePrefs(app)
                val snapshot = SettingsSnapshot.build(app)
                if (!force && snapshot.hash == p.getString(K_HASH, null)) {
                    return@withLock Outcome.Unchanged
                }

                val token = when (val auth = DriveAuth.authorize(app)) {
                    is DriveAuthResult.Token -> auth.accessToken
                    is DriveAuthResult.NeedsConsent -> return@withLock problem(
                        app,
                        "Google Drive access has to be allowed again. Open Backup & Restore, turn the switch off and on.",
                        attention = true
                    )
                    is DriveAuthResult.Failed -> return@withLock problem(app, auth.message, attention = false)
                }

                val stamp = System.currentTimeMillis()
                val props = mapOf(
                    "createdAt" to stamp.toString(),
                    "device" to android.os.Build.MODEL.orEmpty().take(60),
                    "appVersion" to appVersion(app).take(30)
                )
                val id = DriveApi.upsert(token, FILE_NAME, snapshot.json, props, p.getString(K_FILE_ID, null))

                val now = System.currentTimeMillis()
                p.edit()
                    .putString(K_FILE_ID, id)
                    .putString(K_HASH, snapshot.hash)
                    .putLong(K_STAMP, stamp)
                    .putLong(K_LAST_AT, now)
                    .putString(K_STATUS, "")
                    .putBoolean(K_STATUS_ERROR, false)
                    .apply()
                _state.value = _state.value.copy(lastBackupAt = now, status = "", statusIsError = false)
                Outcome.Uploaded
            } catch (e: DriveApi.DriveException) {
                when {
                    e.apiDisabled -> problem(app, "The Google Drive API is not enabled in your Google Cloud project. See DRIVE_BACKUP_SETUP.md.", attention = true)
                    e.code == 401 || e.code == 429 || e.code in 500..599 -> problem(app, "Google Drive is not available right now (${e.code}). Will retry.", attention = false)
                    else -> problem(app, e.message ?: "Google Drive error ${e.code}", attention = true)
                }
            } catch (e: IOException) {
                problem(app, "No internet connection. Will retry when you are online.", attention = false)
            } catch (e: Exception) {
                Log.e(TAG, "Backup failed", e)
                problem(app, "Backup failed: ${e.message}", attention = false)
            } finally {
                setBusy(false)
            }
        }
    }

    private fun problem(app: Context, message: String, attention: Boolean): Outcome {
        statePrefs(app).edit().putString(K_STATUS, message).putBoolean(K_STATUS_ERROR, true).apply()
        _state.value = _state.value.copy(status = message, statusIsError = true)
        return if (attention) Outcome.NeedsAttention(message) else Outcome.Retry(message)
    }

    // ------------------------------------------------------------------ restore

    /** Looks at what is on Drive (without changing anything). */
    suspend fun peekRemote(context: Context): PeekResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        try {
            val token = when (val auth = DriveAuth.authorize(app)) {
                is DriveAuthResult.Token -> auth.accessToken
                is DriveAuthResult.NeedsConsent -> return@withContext PeekResult.Error("Google Drive access has to be allowed first.")
                is DriveAuthResult.Failed -> return@withContext PeekResult.Error(auth.message)
            }
            val remote = DriveApi.find(token, FILE_NAME) ?: return@withContext PeekResult.None
            val mine = remote.createdAt > 0L && remote.createdAt == statePrefs(app).getLong(K_STAMP, -1L)
            PeekResult.Found(RemoteInfo(remote.createdAt, remote.device, mine))
        } catch (e: DriveApi.DriveException) {
            PeekResult.Error(
                if (e.apiDisabled) "The Google Drive API is not enabled in your Google Cloud project. See DRIVE_BACKUP_SETUP.md."
                else e.message ?: "Google Drive error ${e.code}"
            )
        } catch (e: IOException) {
            PeekResult.Error("No internet connection.")
        } catch (e: Exception) {
            PeekResult.Error("Could not reach Google Drive: ${e.message}")
        }
    }

    /** Downloads the backup and applies it. The app has to be restarted after [RestoreOutcome.Done]. */
    suspend fun restore(context: Context): RestoreOutcome = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        mutex.withLock {
            setBusy(true)
            restoring = true
            try {
                val token = when (val auth = DriveAuth.authorize(app)) {
                    is DriveAuthResult.Token -> auth.accessToken
                    is DriveAuthResult.NeedsConsent -> return@withLock RestoreOutcome.Failed("Google Drive access has to be allowed first.")
                    is DriveAuthResult.Failed -> return@withLock RestoreOutcome.Failed(auth.message)
                }
                val remote = DriveApi.find(token, FILE_NAME) ?: return@withLock RestoreOutcome.NothingOnDrive
                val text = DriveApi.download(token, remote.id)
                val result = SettingsSnapshot.apply(app, text)
                if (!result.ok) return@withLock RestoreOutcome.Failed(result.message)

                // What is on the phone now equals what is on Drive, so remember that and do not upload it again.
                statePrefs(app).edit()
                    .putString(K_HASH, SettingsSnapshot.build(app).hash)
                    .putString(K_FILE_ID, remote.id)
                    .putLong(K_STAMP, remote.createdAt)
                    .apply()
                try {
                    WorkManager.getInstance(app).cancelUniqueWork(WORK_NAME)
                } catch (_: Exception) {
                }
                RestoreOutcome.Done(result.message)
            } catch (e: DriveApi.DriveException) {
                RestoreOutcome.Failed(e.message ?: "Google Drive error ${e.code}")
            } catch (e: IOException) {
                RestoreOutcome.Failed("No internet connection.")
            } catch (e: Exception) {
                Log.e(TAG, "Restore failed", e)
                RestoreOutcome.Failed("Restore failed: ${e.message}")
            } finally {
                restoring = false
                setBusy(false)
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun setBusy(busy: Boolean) {
        _state.value = _state.value.copy(busy = busy)
    }

    private fun statePrefs(app: Context): SharedPreferences =
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun appVersion(app: Context): String = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
    } catch (e: Exception) {
        ""
    }
}
