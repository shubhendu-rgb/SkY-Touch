package com.example.widget.todo

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.R
import com.example.data.TodoStore

/**
 * The "task completed" feedback: a short chime ([R.raw.todo_complete]) plus a light haptic tick.
 *
 * The chime is played on the system sound stream, so it follows the phone's volume and is skipped when the phone is
 * on silent or vibrate (the haptic tick still happens). Swap the sound by replacing res/raw/todo_complete.wav.
 */
object TodoFeedback {

    /** Plays the completion feedback according to the user's sound / haptic switches. */
    fun onTaskCompleted(context: Context) {
        val app = context.applicationContext
        if (TodoStore.hapticEnabled(app)) tick(app)
        if (TodoStore.soundEnabled(app)) playChime(app, respectSilentMode = true)
    }

    /** Used by the "Test sound" button in the app: plays even if the haptic switch is off. */
    fun preview(context: Context) {
        playChime(context.applicationContext, respectSilentMode = false)
    }

    private fun playChime(app: Context, respectSilentMode: Boolean) {
        try {
            val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (respectSilentMode && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val player = MediaPlayer.create(app, R.raw.todo_complete, attrs, audio.generateAudioSessionId())
                ?: return
            player.setOnCompletionListener { it.release() }
            player.setOnErrorListener { mp, _, _ -> mp.release(); true }
            player.start()
        } catch (_: Throwable) {
            // Sound is a nicety; never let it break completing a task.
        }
    }

    @Suppress("DEPRECATION")
    private fun tick(app: Context) {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator == null || !vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vibrator.vibrate(18)
            }
        } catch (_: Throwable) {
        }
    }
}
