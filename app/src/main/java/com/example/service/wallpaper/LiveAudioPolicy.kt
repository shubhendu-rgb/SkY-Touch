package com.example.service.wallpaper

import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import com.example.service.OtpNotificationListenerService

/**
 * Audio rules shared by every video live wallpaper:
 *  - a master volume that scales the volume of ALL video wallpapers at once,
 *  - "auto mute": the wallpaper goes silent while another app is playing audio / video and comes
 *    back to its volume as soon as that app stops.
 */
object LiveAudioPolicy {
    private const val PREFS = "sky_live_wallpaper_prefs"
    const val KEY_MASTER_VOLUME = "live_master_volume"
    const val KEY_AUTO_MUTE = "live_auto_mute_other_apps"

    fun masterVolume(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat(KEY_MASTER_VOLUME, 1f).coerceIn(0f, 1f)

    fun setMasterVolume(context: Context, volume: Float) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_MASTER_VOLUME, volume.coerceIn(0f, 1f)).apply()
    }

    fun isAutoMuteEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_MUTE, true)

    fun setAutoMuteEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_MUTE, enabled).apply()
    }

    /** Final volume (0..1) a video wallpaper should play at right now. */
    fun effectiveVolume(context: Context, config: LiveWallpaperConfig, otherAppPlaying: Boolean): Float {
        if (config.isMuted) return 0f
        if (otherAppPlaying && isAutoMuteEnabled(context)) return 0f
        return (config.volume.coerceIn(0f, 1f) * masterVolume(context)).coerceIn(0f, 1f)
    }

    /**
     * True when an app other than SkY Touch is playing sound.
     * [ownPlayerHasAudio] must be true when the wallpaper's own player is running a video that has an
     * audio track (that player shows up in the system's list of active players and is subtracted).
     */
    fun isOtherAppPlaying(context: Context, ownPlayerHasAudio: Boolean): Boolean {
        // 1) Media sessions of other apps (needs the notification access SkY Touch already uses for code detection).
        try {
            val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            val sessions = msm?.getActiveSessions(ComponentName(context, OtpNotificationListenerService::class.java))
            if (sessions != null) {
                for (s in sessions) {
                    if (s.packageName == context.packageName) continue
                    when (s.playbackState?.state) {
                        PlaybackState.STATE_PLAYING,
                        PlaybackState.STATE_BUFFERING,
                        PlaybackState.STATE_FAST_FORWARDING,
                        PlaybackState.STATE_REWINDING -> return true
                    }
                }
            }
        } catch (_: Exception) {
            // notification access not granted: fall through to the generic check
        }

        // 2) Any other active audio player (games, browsers, apps without a media session).
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val others = am.activePlaybackConfigurations.count { cfg ->
                    val usage = cfg.audioAttributes.usage
                    usage == AudioAttributes.USAGE_MEDIA ||
                        usage == AudioAttributes.USAGE_GAME ||
                        usage == AudioAttributes.USAGE_UNKNOWN
                }
                others - (if (ownPlayerHasAudio) 1 else 0) > 0
            } else {
                am.isMusicActive && !ownPlayerHasAudio
            }
        } catch (_: Exception) {
            false
        }
    }
}
