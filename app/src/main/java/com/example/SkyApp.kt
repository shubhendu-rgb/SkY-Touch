package com.example

import android.app.Application
import com.example.util.DriveBackupManager

/**
 * Application class. Its only job right now is to start the Google Drive auto-backup watcher (when the user has
 * turned the backup on) as soon as the process starts, so settings changed from any place (the app, the notch,
 * widgets, tiles, services) are noticed.
 */
class SkyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DriveBackupManager.init(this)
    }
}
