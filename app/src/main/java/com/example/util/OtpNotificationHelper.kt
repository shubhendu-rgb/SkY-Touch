package com.example.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity
import com.example.R
import com.example.service.OtpActionReceiver
import kotlinx.coroutines.delay

object OtpNotificationHelper {

    const val CHANNEL_ID = "otp_codes_channel"
    private const val CHANNEL_NAME = "Verification & OTP Alerts"
    private const val CHANNEL_DESCRIPTION = "Instant notifications and quick-copy actions for verification codes and OTPs"

    /** Only one OTP notification is ever shown, so it always uses the same id. */
    const val OTP_NOTIFICATION_ID = 1001

    /** A detected code waits this long before its notification appears. */
    const val SHOW_DELAY_MS = 2000L

    /** Bumped for every new code; a waiting notification only posts if it is still the latest. */
    private val latestRequest = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Quiet channel used only to bring the banner back (see [BANNER_REPEATS]). Same importance as the main channel
     * so the banner pops up again, but without sound or vibration, so it never rings twice.
     */
    private const val BANNER_CHANNEL_ID = "otp_codes_banner_channel"
    private const val BANNER_CHANNEL_NAME = "Verification code banner (stays longer)"

    /**
     * Android decides how long a pop-up banner stays (about 5 seconds) and an app cannot change that. To keep the
     * code on screen longer, the same notification is shown again quietly this many times, one after the other,
     * as long as it is still there (not copied, dismissed or replaced by a newer code).
     */
    private const val BANNER_REPEATS = 2

    /** Time between two banners: a little under the system's banner time, so the next one follows right away. */
    private const val BANNER_REPEAT_DELAY_MS = 4_500L

    /** How long the code notification stays in the notification shade. */
    private const val NOTIFICATION_LIFETIME_MS = 3 * 60 * 1000L

    /** Bumped for every new code and when the notification is dismissed; waiting banner repeats check it. */
    private val bannerToken = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var postedAtElapsed = 0L

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** Stops the pending banner repeats (called when the notification is copied or dismissed). */
    fun cancelBannerRepeats() {
        bannerToken.incrementAndGet()
    }

    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, importance).apply {
                description = CHANNEL_DESCRIPTION
                enableLights(true)
                lightColor = Color.CYAN
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 150, 100, 150)
                setShowBadge(true)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
            }
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.createNotificationChannel(channel)

            val bannerChannel = NotificationChannel(BANNER_CHANNEL_ID, BANNER_CHANNEL_NAME, importance).apply {
                description = "Shows the verification code banner again for a few more seconds. Silent."
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
            }
            notificationManager?.createNotificationChannel(bannerChannel)
        }
    }

    /**
     * Shows the notification for a freshly detected code after [SHOW_DELAY_MS] (2 seconds).
     *
     * - The notification that is currently on screen (from an older code) is removed right away.
     * - If another code is detected during the 2 second wait, this one is dropped and only the
     *   newest code is ever shown.
     *
     * Suspends for the delay so callers that must stay alive can await it.
     */
    suspend fun postOtpNotificationDelayed(
        context: Context,
        code: String,
        sourcePackage: String = "",
        snippet: String = ""
    ) {
        val appContext = context.applicationContext
        val myRequest = latestRequest.incrementAndGet()

        // Remove the older notification immediately, so only the latest code is shown
        cancelBannerRepeats()
        try {
            NotificationManagerCompat.from(appContext).cancel(OTP_NOTIFICATION_ID)
        } catch (_: Exception) {}

        delay(SHOW_DELAY_MS)

        // A newer code arrived while waiting: it will show its own notification
        if (latestRequest.get() != myRequest) return

        postOtpNotification(appContext, code, sourcePackage, snippet)
    }

    fun postOtpNotification(
        context: Context,
        code: String,
        sourcePackage: String = "",
        snippet: String = ""
    ): Int {
        createNotificationChannel(context)

        val notificationManagerCompat = NotificationManagerCompat.from(context)
        if (!notificationManagerCompat.areNotificationsEnabled()) {
            return -1
        }

        val token = bannerToken.incrementAndGet() // a newer code cancels the repeats of the older one
        postedAtElapsed = SystemClock.elapsedRealtime()

        return try {
            notificationManagerCompat.notify(
                OTP_NOTIFICATION_ID,
                buildNotification(context, code, CHANNEL_ID, quietRepeat = false)
            )
            scheduleBannerRepeat(context.applicationContext, code, token, round = 1)
            OTP_NOTIFICATION_ID
        } catch (_: SecurityException) {
            -1
        }
    }

    /**
     * Brings the banner back after [BANNER_REPEAT_DELAY_MS], up to [BANNER_REPEATS] times. Each repeat is the same
     * notification again on the quiet channel, so the code stays on screen for roughly (repeats + 1) x the system
     * banner time. Nothing is repeated once the notification is gone or a newer code replaced it.
     */
    private fun scheduleBannerRepeat(context: Context, code: String, token: Long, round: Int) {
        if (round > BANNER_REPEATS) return
        mainHandler.postDelayed({
            if (bannerToken.get() != token) return@postDelayed
            if (!isOtpNotificationShowing(context)) return@postDelayed
            if (!canRepeatBanner(context)) return@postDelayed
            try {
                NotificationManagerCompat.from(context).notify(
                    OTP_NOTIFICATION_ID,
                    buildNotification(context, code, BANNER_CHANNEL_ID, quietRepeat = true)
                )
            } catch (_: SecurityException) {
                return@postDelayed
            }
            scheduleBannerRepeat(context, code, token, round + 1)
        }, BANNER_REPEAT_DELAY_MS)
    }

    /** Is the code notification still in the shade (not copied, swiped away or timed out)? */
    private fun isOtpNotificationShowing(context: Context): Boolean = try {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.activeNotifications.any { it.id == OTP_NOTIFICATION_ID && it.packageName == context.packageName }
    } catch (_: Exception) {
        false
    }

    /**
     * Only repeat when the person still allows banners: if they turned the main channel's pop-ups off (or blocked
     * the quiet channel) in the system settings, that choice is respected.
     */
    private fun canRepeatBanner(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        val main = nm.getNotificationChannel(CHANNEL_ID)
        val quiet = nm.getNotificationChannel(BANNER_CHANNEL_ID)
        return main != null && quiet != null &&
            main.importance >= NotificationManager.IMPORTANCE_HIGH &&
            quiet.importance >= NotificationManager.IMPORTANCE_HIGH
    }

    private fun buildNotification(
        context: Context,
        code: String,
        channelId: String,
        quietRepeat: Boolean
    ): android.app.Notification {
        val notificationId = OTP_NOTIFICATION_ID

        // Content Intent: Open MainActivity
        val appIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("OPEN_SCREEN", "CODE_DETECTION")
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action Intent: Copy code to clipboard directly from notification
        val copyIntent = Intent(context, OtpActionReceiver::class.java).apply {
            action = OtpActionReceiver.ACTION_COPY_CODE
            putExtra(OtpActionReceiver.EXTRA_CODE, code)
            putExtra(OtpActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val copyPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId * 10 + 1,
            copyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // The countdown and the timeout keep running from the first banner, they do not restart on a repeat
        val expiresAtElapsed = postedAtElapsed + NOTIFICATION_LIFETIME_MS
        val remainingMs = (expiresAtElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(1_000L)

        val remoteViews = android.widget.RemoteViews(context.packageName, R.layout.notification_otp).apply {
            setTextViewText(R.id.notification_code_text, code)
            setOnClickPendingIntent(R.id.notification_copy_btn, copyPendingIntent)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                setChronometerCountDown(R.id.notification_timer, true)
            }
            setChronometer(R.id.notification_timer, expiresAtElapsed, "%s", true)
        }

        return NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_otp_notification)
            .setContentTitle("Verification Code")
            .setContentText(code)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setTimeoutAfter(remainingMs)
            .setContentIntent(contentPendingIntent)
            // The first banner rings and vibrates; the repeats are silent (also on Android 7 and older, which
            // have no channels)
            .setDefaults(if (quietRepeat) 0 else NotificationCompat.DEFAULT_ALL)
            .setOnlyAlertOnce(false)
            .setCustomContentView(remoteViews)
            .setCustomHeadsUpContentView(remoteViews)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .build()
    }

    private fun getAppLabel(context: Context, packageName: String): String {
        if (packageName.isBlank() || packageName == context.packageName) return ""
        return try {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            packageName.substringAfterLast('.')
        }
    }
}
