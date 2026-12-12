package com.example.service

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Invisible helper: opens the system folder picker, remembers the chosen folder for the Side Deck
 * Documents view, then brings the deck back.
 */
class SideDeckFolderPickerActivity : ComponentActivity() {

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val name = SideDeckPrefs.saveFolderFromPicker(applicationContext, uri)
            Toast.makeText(applicationContext, "Folder added: $name", Toast.LENGTH_SHORT).show()
        }
        val reopen = intent?.getBooleanExtra(EXTRA_REOPEN_DECK, true) ?: true
        finish()
        if (reopen) {
            Handler(Looper.getMainLooper()).postDelayed({
                NotchAccessibilityService.instance?.openSideDeckPanel()
            }, 350L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            try {
                picker.launch(null)
            } catch (_: Exception) {
                Toast.makeText(this, "No folder picker available on this device", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    companion object {
        const val EXTRA_REOPEN_DECK = "reopen_deck"
    }
}
