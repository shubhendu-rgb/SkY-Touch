package com.example.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.util.DriveBackupManager

/** Runs a Google Drive settings backup in the background (waits for internet, retries by itself). */
class DriveBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return when (DriveBackupManager.backupNow(applicationContext, force = false)) {
            is DriveBackupManager.Outcome.Uploaded,
            is DriveBackupManager.Outcome.Unchanged,
            is DriveBackupManager.Outcome.Skipped -> Result.success()
            is DriveBackupManager.Outcome.Retry -> if (runAttemptCount < 6) Result.retry() else Result.failure()
            is DriveBackupManager.Outcome.NeedsAttention -> Result.failure()
        }
    }
}
