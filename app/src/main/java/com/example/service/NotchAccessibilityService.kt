package com.example.service

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.DragEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.example.util.GameMode
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.text.TextUtils
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.graphics.Outline
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import android.app.WallpaperManager
import com.example.service.wallpaper.LiveWallpaperManager
import com.example.data.AppDatabase
import com.example.data.AutoClickConfigEntity
import com.example.data.GestureActionEntity
import com.example.data.NotchAreaGeometry
import com.example.data.NotchAreas
import com.example.data.NotchConfigEntity
import com.example.data.toAreaGeometry
import com.example.util.WebLinkHelper
import com.example.data.NotchRepository
import com.example.data.SideDeckConfigEntity
import com.example.data.TextAssistantConfigEntity
import com.example.data.TextSnippetEntity
import com.example.util.GeminiTextHelper
import java.util.regex.Pattern
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import com.example.util.QuietHours
import android.net.ConnectivityManager
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.AirplanemodeInactive
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.PowerOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlin.math.abs
import android.hardware.Camera
import android.media.MediaRecorder
import android.graphics.SurfaceTexture
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Date
import android.os.Environment
import android.os.StatFs
import java.io.File
import android.content.pm.PackageManager
import android.service.quicksettings.TileService
import android.content.ComponentName

class NotchAccessibilityService : AccessibilityService() {

    companion object {
        /** In landscape the Side Deck handle is centred this far down the screen (0.33 = the upper third). */
        private const val LANDSCAPE_HANDLE_CENTER = 0.33f
        private const val TAG = "NotchService"
        var isRunning = false
            private set
        var instance: NotchAccessibilityService? = null
            private set
        val isAutoClickRunning: Boolean
            get() = instance?.autoClickEngine?.isRunning?.value == true
        var isAutoClickMenuVisible: Boolean = false
            private set

        val isSilentRecording: Boolean
            get() = instance?.let { it.isRecordingBack || it.isRecordingFront } ?: false

        val isRecordingBackActive: Boolean
            get() = instance?.isRecordingBack == true

        val isRecordingFrontActive: Boolean
            get() = instance?.isRecordingFront == true

        fun stopSilentRecording(context: Context? = null): Boolean {
            val inst = instance
            if (inst == null) {
                context?.sendBroadcast(Intent("com.example.ACTION_STOP_RECORDING").apply {
                    setPackage(context.packageName)
                })
                return false
            }
            var stopped = false
            if (inst.isRecordingBack) {
                inst.stopBackCameraRecord()
                stopped = true
            }
            if (inst.isRecordingFront) {
                inst.stopFrontCameraRecord()
                stopped = true
            }
            updateStopRecordingTile(inst)
            return stopped
        }

        fun updateStopRecordingTile(context: Context) {
            try {
                TileService.requestListeningState(
                    context,
                    ComponentName(context, com.example.service.tiles.StopRecordingTileService::class.java)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed to request tile listening state", e)
            }
        }

        fun executeActionExternal(action: GestureActionEntity): Boolean {
            val s = instance ?: return false
            s.executeAction(action)
            return true
        }

        /**
         * Shows (or hides) a visible marker on the real screen at the exact position of every notch gesture
         * area, so the position can be seen while it is edited. [selectedAreaId] is highlighted.
         * The marker hides itself if it is not refreshed for 90 seconds (e.g. the app was closed).
         */
        /** Slides the Quick Notes panel down from the top (used by the note editor after saving). */
        fun openNotesPanel() {
            val s = instance ?: return
            s.handler.post { s.notesOverlay.show() }
        }

        fun setPositionPreview(enabled: Boolean, selectedAreaId: Int = 1) {
            val s = instance ?: return
            s.handler.post { s.applyPositionPreview(enabled, selectedAreaId) }
        }
    }

    // ---- Live position preview (visible markers drawn over the notch gesture areas) ----
    private class PreviewHolder(
        val container: FrameLayout,
        val label: android.widget.TextView,
        val background: android.graphics.drawable.GradientDrawable
    )

    private val notesOverlay by lazy { NotesOverlay(this) }
    private var tempLockRestoreRunnable: Runnable? = null

    private val previewHolders = mutableMapOf<Int, PreviewHolder>()
    private var previewEnabled = false
    private var previewSelectedId = 1
    private val previewTimeoutRunnable = Runnable { applyPositionPreview(false, previewSelectedId) }

    private fun applyPositionPreview(enabled: Boolean, selectedId: Int) {
        previewEnabled = enabled
        previewSelectedId = selectedId
        handler.removeCallbacks(previewTimeoutRunnable)
        if (enabled) handler.postDelayed(previewTimeoutRunnable, 90_000L)
        refreshPositionPreview()
    }

    private fun refreshPositionPreview() {
        val geometries = if (previewEnabled) allAreaGeometries() else emptyList()

        // Remove markers of areas that are gone (or everything when the preview is off)
        val iterator = previewHolders.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (geometries.none { it.id == entry.key }) {
                try { windowManager.removeView(entry.value.container) } catch (_: Exception) {}
                iterator.remove()
            }
        }

        val density = resources.displayMetrics.density
        for (g in geometries) {
            val selected = g.id == previewSelectedId
            val params = WindowManager.LayoutParams().apply {
                width = areaWidthPx(g, density)
                height = areaHeightPx(g, density)
                type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                format = PixelFormat.TRANSLUCENT
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = (g.xOffsetDp * density).toInt()
                y = (g.yOffsetDp * density).toInt()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
            val fill = if (selected) android.graphics.Color.argb(170, 255, 152, 0) else android.graphics.Color.argb(120, 79, 195, 247)
            val stroke = if (selected) android.graphics.Color.WHITE else android.graphics.Color.argb(200, 255, 255, 255)
            val radiusPx = g.cornerRadiusDp * density
            val existing = previewHolders[g.id]
            if (existing == null) {
                val bg = android.graphics.drawable.GradientDrawable()
                val label = android.widget.TextView(this).apply {
                    gravity = Gravity.CENTER
                    setTextColor(android.graphics.Color.WHITE)
                    textSize = 12f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    text = "${g.id}"
                }
                val container = FrameLayout(this)
                container.background = bg
                container.addView(
                    label,
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                )
                bg.cornerRadius = radiusPx
                bg.setColor(fill)
                bg.setStroke((2 * density).toInt(), stroke)
                try {
                    windowManager.addView(container, params)
                    previewHolders[g.id] = PreviewHolder(container, label, bg)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to add position preview", e)
                }
            } else {
                existing.background.cornerRadius = radiusPx
                existing.background.setColor(fill)
                existing.background.setStroke((2 * density).toInt(), stroke)
                try {
                    windowManager.updateViewLayout(existing.container, params)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to update position preview", e)
                }
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    /**
     * One notch gesture area: its overlay window plus its own touch / gesture state machine, so the
     * (up to 3) areas never interfere with each other.
     */
    private inner class NotchArea(var geometry: NotchAreaGeometry) {
        var container: FrameLayout? = null
        var view: View? = null

        var startX = 0f
        var startY = 0f
        var isLongPressed = false
        var isSwipeHoldTriggered = false
        var isSwipeDownTriggered = false
        var currentSwipeHoldDirection: String? = null
        var longPressRunnable: Runnable? = null
        var swipeHoldRunnable: Runnable? = null
        var tapCount = 0
        var lastTapUpTime = 0L
        var pendingTapRunnable: Runnable? = null
    }

    private val notchAreas = mutableListOf<NotchArea>()
    private var extraAreaGeometries: List<NotchAreaGeometry> = emptyList()

    var autoClickEngine: com.example.service.AutoClickEngine? = null
        private set

    // Side Deck state
    private var sideDeckConfig = SideDeckConfigEntity()
    private var sideDeckHandleContainer: FrameLayout? = null
    private var sideDeckPanelContainer: FrameLayout? = null

    // Text Assistant & AI Snippets state
    private var textAssistantConfig = TextAssistantConfigEntity()
    private var textSnippets: List<TextSnippetEntity> = emptyList()
    private var isProcessingTextTransform = false
    private var lastReplacedText: String? = null
    private var lastReplacedTime: Long = 0L
    private var previousTextBeforeReplacement: String? = null

    private var inlineSpinnerJob: Job? = null
    private val spinnerFrames = listOf("◐", "◓", "◑", "◒")

    private lateinit var appPrefs: android.content.SharedPreferences
    private var notchMasterEnabled = true
    private val prefListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
        if (key == "notch_master_toggle") {
            notchMasterEnabled = sharedPreferences.getBoolean("notch_master_toggle", true)
            updateOverlayVisibility()
        }
    }

    private lateinit var repository: NotchRepository
    private var notchConfig = NotchConfigEntity()
    private var gestureActions = mapOf<String, GestureActionEntity>()

    // Gesture detection settings (the per-area touch state lives in NotchArea)
    private val swipeThreshold = 50f
    private val handler = Handler(Looper.getMainLooper())
    private val multiTapTimeout = 320L
    private val swipeHoldTimeout = 450L

    // Continuous repeating hold action for volume and brightness
    private var continuousHoldRunnable: Runnable? = null
    private var holdActionStartTime: Long = 0L
    private var brightnessToast: Toast? = null

    private var isFlashlightOn = false

    // Spy Cam recording state
    private var backCameraRecorder: MediaRecorder? = null
    private var backCamera: Camera? = null
    private var isRecordingBack = false

    private var frontCameraRecorder: MediaRecorder? = null
    private var frontCamera: Camera? = null
    private var isRecordingFront = false

    private var currentForegroundPackage: String? = null

    private val stopRecordingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == "com.example.ACTION_STOP_RECORDING") {
                stopBackCameraRecord()
                stopFrontCameraRecord()
            }
        }
    }

    // ---- Night Battery Saver (whole app, sleeping time) ----
    // During the sleeping window the Side Deck handle is removed and the Notch / Dynamic Island overlay is
    // removed and the service stops receiving accessibility events. The wallpaper jobs are cancelled
    // (see NightSaver). Everything returns by itself when the window ends.

    private val nightSaverReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshNightSaverState()
        }
    }

    // ---- Side Deck: hidden on the lock screen (no setting, the handle is simply removed while locked) ----
    private val keyguardManager by lazy { getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager }

    private fun isDeviceLocked(): Boolean = try {
        keyguardManager.isKeyguardLocked
    } catch (_: Exception) {
        false
    }

    private val lockStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Keyguard state settles a moment after the broadcast, so check now and again shortly after
            handler.post { onDeckLockStateMaybeChanged() }
            handler.postDelayed({ onDeckLockStateMaybeChanged() }, 350L)
        }
    }

    private fun onDeckLockStateMaybeChanged() {
        if (isDeviceLocked()) {
            closeSideDeckPanelNow()
            removeSideDeckHandle()
        } else if (sideDeckHandleContainer == null) {
            updateSideDeckHandle()
        }
        updateOverlayVisibility()
    }

    private val nightSaverPrefsListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith(QuietHours.NIGHT_SAVER)) {
                handler.post { refreshNightSaverState() }
            }
        }

    @Volatile private var nightSuspended = false
    @Volatile private var gameSuspended = false
    private var imePackages: Set<String>? = null

    // Night Battery Saver is per item: each part only stops when the user chose it (see NightItem).
    private fun notchSuspended(): Boolean =
        gameSuspended || com.example.util.NightSaver.shouldStop(this, com.example.util.NightItem.NOTCH_GESTURES)

    private fun sideDeckSuspended(): Boolean =
        gameSuspended || com.example.util.NightSaver.shouldStop(this, com.example.util.NightItem.SIDE_DECK)

    private fun autoClickSuspended(): Boolean =
        gameSuspended || com.example.util.NightSaver.shouldStop(this, com.example.util.NightItem.AUTO_CLICK)

    /** Apps that may show on top of a game without the game being closed (status bar, keyboard...). */
    private fun isIgnorableOverlayPackage(pkg: String): Boolean {
        if (pkg == "android" || pkg == "com.android.systemui") return true
        var ime = imePackages
        if (ime == null) {
            ime = try {
                (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .enabledInputMethodList.map { it.packageName }.toSet()
            } catch (_: Exception) { emptySet() }
            imePackages = ime
        }
        return ime.contains(pkg)
    }

    /** Game Mode: called for every window change; enters / leaves the game state. */
    private fun checkGameForeground(pkgRaw: CharSequence?) {
        val pkg = pkgRaw?.toString().orEmpty()
        if (pkg.isEmpty()) return
        if (!GameMode.isEnabled(this)) {
            if (gameSuspended) setGameSuspended(false)
            return
        }
        if (gameSuspended) {
            if (pkg != currentGamePackage && !isIgnorableOverlayPackage(pkg)) setGameSuspended(false)
        } else if (GameMode.isGame(this, pkg)) {
            currentGamePackage = pkg
            setGameSuspended(true)
        }
    }

    private var currentGamePackage: String? = null

    private fun setGameSuspended(value: Boolean) {
        if (gameSuspended == value) return
        gameSuspended = value
        GameMode.active = value
        if (!value) currentGamePackage = null
        applySuspendState()
    }

    /** Settings of Game Mode changed in the app (switch or game list). */
    fun onGameModeSettingsChanged() {
        handler.post {
            val stillGame = GameMode.isEnabled(this) && currentGamePackage?.let { GameMode.isGame(this, it) } == true
            if (gameSuspended && !stillGame) setGameSuspended(false)
        }
    }

    /** True while the accessibility events themselves are switched off by Night Battery Saver. */
    private fun isNightSaverActive(): Boolean =
        com.example.util.NightSaver.shouldStop(this, com.example.util.NightItem.ACCESSIBILITY_EVENTS)

    /** Screen on / time change / settings change: re-check; NightSaver.sync() does the rest when the state flipped. */
    private fun refreshNightSaverState() {
        com.example.util.NightSaver.sync(this)
    }

    /**
     * Called by NightSaver when the sleeping window starts or ends (or its settings change).
     * Start: overlays are REMOVED (not just hidden), auto click stops and the service stops receiving
     * accessibility events at all. End: everything comes back by itself.
     */
    fun onNightSaverChanged() {
        handler.post { applySuspendState() }
    }

    /**
     * Applies the stopped / running state to every part separately: Game Mode stops everything, Night Battery
     * Saver only stops the parts the user chose (Side Deck, notch gestures, auto click, accessibility events).
     */
    private fun applySuspendState() {
        handler.post {
            nightSuspended = isNightSaverActive()
            if (autoClickSuspended()) {
                try { autoClickEngine?.stop(if (gameSuspended) "Game Mode" else "Night Battery Saver") } catch (_: Exception) {}
            }
            if (notchSuspended()) {
                stopContinuousHoldAction()
                stopInlineSpinner()
                removeOverlay()
            } else {
                updateOverlay()
            }
            if (sideDeckSuspended()) {
                removeSideDeckHandle()
                closeSideDeckPanel()
            } else {
                updateSideDeckHandle()
            }
            updateOverlayVisibility()
            applyEventMask()
        }
    }

    /**
     * Only ask Android for the events that are really needed. Text events (every keystroke in every app) are
     * requested only while the Text Assistant is on, and during the night nothing is requested at all.
     */
    private fun applyEventMask() {
        try {
            val info = serviceInfo ?: return
            val wanted = when {
                nightSuspended -> 0
                // Game Mode: only window changes, so we notice when the game is closed
                gameSuspended -> AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                textAssistantConfig.enabled ->
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
                        AccessibilityEvent.TYPE_VIEW_FOCUSED
                else -> AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            }
            if (info.eventTypes != wanted) {
                info.eventTypes = wanted
                serviceInfo = info
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not update accessibility event mask: ${e.message}")
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val db = AppDatabase.getDatabase(this)
        repository = NotchRepository(db)
        
        val filter = IntentFilter("com.example.ACTION_STOP_RECORDING")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stopRecordingReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(stopRecordingReceiver, filter)
        }

        val sleepFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(nightSaverReceiver, sleepFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(nightSaverReceiver, sleepFilter)
            }
            QuietHours.prefs(this).registerOnSharedPreferenceChangeListener(nightSaverPrefsListener)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register Night Saver receiver", e)
        }

        try {
            val lockFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(lockStateReceiver, lockFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(lockStateReceiver, lockFilter)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register lock state receiver", e)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        watchCalls(true)
        isRunning = true
        instance = this
        Log.d(TAG, "Service Connected")
        NotchAreas.init(this)
        com.example.data.NotesStore.init(this)
        scheduleTempLockRestoreCheck()
        extraAreaGeometries = NotchAreas.extraAreas.value
        autoClickEngine = com.example.service.AutoClickEngine(this, repository, serviceScope)

        appPrefs = getSharedPreferences("app_prefs", android.content.Context.MODE_PRIVATE)
        notchMasterEnabled = appPrefs.getBoolean("notch_master_toggle", true)
        appPrefs.registerOnSharedPreferenceChangeListener(prefListener)
        nightSuspended = isNightSaverActive()
        applyEventMask()

        serviceScope.launch {
            // Ensure repository has default configuration
            repository.initializeDefaultsIfNeeded()

            // Observe notch config updates
            launch {
                repository.configFlow.collectLatest { config ->
                    Log.d(TAG, "Config updated: $config")
                    notchConfig = config
                    updateOverlay()
                }
            }

            // Observe extra notch gesture areas (areas 2 and 3)
            launch {
                NotchAreas.extraAreas.collectLatest { areas ->
                    extraAreaGeometries = areas
                    updateOverlay()
                }
            }

            // Observe side deck config updates
            launch {
                repository.sideDeckConfigFlow.collectLatest { config ->
                    Log.d(TAG, "Side Deck config updated: $config")
                    sideDeckConfig = config
                    updateSideDeckHandle()
                }
            }

            // Observe gesture actions
            launch {
                repository.actionsFlow.collectLatest { actions ->
                    Log.d(TAG, "Actions updated: ${actions.size}")
                    gestureActions = actions.associateBy { it.gestureName }
                }
            }

            // Observe Text Assistant config
            launch {
                repository.textAssistantConfigFlow.collectLatest { config ->
                    Log.d(TAG, "Text Assistant config updated: enabled=${config.enabled}, prefix=${config.triggerPrefix}")
                    textAssistantConfig = config
                    applyEventMask()
                }
            }

            // Observe Text Snippets
            launch {
                repository.snippetsFlow.collectLatest { snippets ->
                    Log.d(TAG, "Text Snippets updated: count=${snippets.size}")
                    textSnippets = snippets
                }
            }

            // Observe AutoClick config for menu visibility
            launch {
                repository.autoClickConfigFlow.collectLatest { config ->
                    isAutoClickMenuVisible = config.isMenuVisible
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Side Deck: an open deck was laid out for the old orientation, so close it, then put the handle
        // back where it belongs for the new orientation (height of the screen changed).
        closeSideDeckPanelNow()
        updateSideDeckHandle()
        // The system finishes updating the screen size slightly after the callback, so place it once more.
        handler.postDelayed({ updateSideDeckHandle(); updateOverlayVisibility() }, 250L)
        if (notchSuspended()) return
        updateOverlayVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            checkGameForeground(event.packageName)
            // Live wallpaper runs only on the home screen
            event.packageName?.toString()?.let { pkg ->
                com.example.service.wallpaper.LiveWallpaperGate.onForegroundPackage(
                    this, pkg, isIgnorableOverlayPackage(pkg)
                )
            }
        }
        // Night Battery Saver / Game Mode: do nothing at all
        if (nightSuspended || gameSuspended) return

        event.packageName?.toString()?.let { pkg ->
            if (pkg.isNotEmpty() && pkg != "android" && pkg != currentForegroundPackage) {
                currentForegroundPackage = pkg
                autoClickEngine?.onAppChanged(pkg)
                updateOverlayVisibility()
            }
        }
        // Side Deck drag and drop: remember the last normal app window, it is the share target when the
        // foreground package is briefly one of our own overlays or the system UI.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { pkg -> if (isShareTarget(pkg)) lastRealAppPackage = pkg }
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                if (textAssistantConfig.enabled) {
                    handleTextInterception(event)
                }
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (textAssistantConfig.enabled && !isProcessingTextTransform) {
                    stopInlineSpinner()
                }
                updateOverlayVisibility()
            }
        }
    }

    private fun handleTextInterception(event: AccessibilityEvent) {
        if (!textAssistantConfig.enabled) return
        if (isProcessingTextTransform) return

        val sourceNode = event.source ?: return
        try {
            if (!sourceNode.isEditable) {
                sourceNode.recycle()
                return
            }

            val text = sourceNode.text?.toString() ?: ""
            if (text.isEmpty()) {
                sourceNode.recycle()
                return
            }

            val now = System.currentTimeMillis()
            if (text == lastReplacedText && now - lastReplacedTime < 1500L) {
                sourceNode.recycle()
                return
            }

            val prefix = textAssistantConfig.triggerPrefix.ifEmpty { "?" }

            if (textAssistantConfig.enableNumericTriggers && handleDynamicNumericTrigger(text, prefix, sourceNode)) {
                return
            }

            if (textAssistantConfig.enableEditingCommands && handleEditingCommands(text, prefix, sourceNode)) {
                return
            }

            val activeSnippets = textSnippets.filter { it.isEnabled }

            for (snippet in activeSnippets) {
                val keyword = snippet.triggerKeyword.trim()
                if (keyword.isEmpty()) continue

                val fullTrigger = "$prefix$keyword"
                // Loosen trigger matching for keyboard autocorrect spaces and trailing punctuation
                val triggerRegex = Regex("${Pattern.quote(fullTrigger)}[\\s,.:;!?\\n\\t]*$", RegexOption.IGNORE_CASE)
                val matchResult = triggerRegex.find(text)

                if (matchResult != null) {
                    val triggerStartIndex = matchResult.range.first
                    val precedingText = text.substring(0, triggerStartIndex).trimEnd()

                    // Record input node screen bounds before clearing trigger or running async work
                    val inputBounds = Rect()
                    sourceNode.getBoundsInScreen(inputBounds)

                    if (!snippet.isAiAction) {
                        // Local instant snippet replacement
                        previousTextBeforeReplacement = precedingText
                        val replacement = snippet.replacementText
                        val newText = if (precedingText.isNotEmpty()) {
                            "$precedingText $replacement"
                        } else {
                            replacement
                        }

                        isProcessingTextTransform = true
                        lastReplacedText = newText
                        lastReplacedTime = System.currentTimeMillis()

                        softHapticPulse(isCompletion = true)
                        replaceTextInTargetNode(sourceNode, newText)
                        handler.postDelayed({ isProcessingTextTransform = false }, 400L)
                        sourceNode.recycle()
                        return
                    } else {
                        // AI LLM text transformation (Gemini)
                        val inputTextToRefine = precedingText.trim()
                        previousTextBeforeReplacement = precedingText

                        isProcessingTextTransform = true
                        softHapticPulse(isCompletion = false)
                        
                        startInlineSpinner(precedingText, sourceNode)

                        // Release original node reference before async network call
                        sourceNode.recycle()

                        serviceScope.launch {
                            val result = GeminiTextHelper.transformText(
                                apiKey = textAssistantConfig.apiKey,
                                modelName = textAssistantConfig.modelName,
                                inputText = inputTextToRefine,
                                instruction = snippet.aiPromptInstruction,
                                context = this@NotchAccessibilityService
                            )

                            withContext(Dispatchers.Main) {
                                stopInlineSpinner()

                                result.onSuccess { generatedText ->
                                    val newText = generatedText
                                    lastReplacedText = newText
                                    lastReplacedTime = System.currentTimeMillis()

                                    // Dynamic Node Re-acquisition
                                    val targetNode = findActiveEditableNode()
                                    replaceTextInTargetNode(targetNode, newText)
                                    softHapticPulse(isCompletion = true)
                                    targetNode?.recycle()
                                }.onFailure { error ->
                                    Log.e(TAG, "Gemini transform failed", error)
                                    
                                    val targetNode = findActiveEditableNode()
                                    replaceTextInTargetNode(targetNode, precedingText)
                                    targetNode?.recycle()
                                    
                                    Toast.makeText(
                                        this@NotchAccessibilityService,
                                        "AI Assistant: ${error.localizedMessage ?: "Failed"}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }

                                handler.postDelayed({ isProcessingTextTransform = false }, 600L)
                            }
                        }
                        return
                    }
                }
            }
            sourceNode.recycle()
        } catch (e: Exception) {
            Log.e(TAG, "Error in text interception", e)
            try {
                sourceNode.recycle()
            } catch (_: Exception) {}
        }
    }

    private fun handleDynamicNumericTrigger(text: String, prefix: String, sourceNode: AccessibilityNodeInfo): Boolean {
        val numericRegex = Regex("${Pattern.quote(prefix)}(\\d+)([_|,])?[\\s.:;!?\\n\\t]*$", RegexOption.IGNORE_CASE)
        val matchResult = numericRegex.find(text) ?: return false

        val count = matchResult.groupValues[1].toIntOrNull() ?: return false
        if (count <= 0) return false
        
        val suffix = matchResult.groups.get(2)?.value
        val isLineByLine = when (suffix) {
            "_" -> true
            "," -> false
            else -> textAssistantConfig.isDefaultMultiplierLineByLine
        }

        val triggerStartIndex = matchResult.range.first
        val precedingText = text.substring(0, triggerStartIndex).trimEnd()

        if (precedingText.isEmpty()) return false

        val wordCount = precedingText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.size
        val separator = if (isLineByLine) "\n" else " "

        if (precedingText.length == 1 && !isLineByLine) {
            val newText = precedingText.repeat(count)
            isProcessingTextTransform = true
            lastReplacedText = newText
            lastReplacedTime = System.currentTimeMillis()
            softHapticPulse(isCompletion = true)
            replaceTextInTargetNode(sourceNode, newText)
            handler.postDelayed({ isProcessingTextTransform = false }, 400L)
            sourceNode.recycle()
            return true
        } else if (precedingText.length == 1 || wordCount <= 3) {
            val newText = List(count) { precedingText }.joinToString(separator)
            isProcessingTextTransform = true
            lastReplacedText = newText
            lastReplacedTime = System.currentTimeMillis()
            softHapticPulse(isCompletion = true)
            replaceTextInTargetNode(sourceNode, newText)
            handler.postDelayed({ isProcessingTextTransform = false }, 400L)
            sourceNode.recycle()
            return true
        } else {
            val inputTextToRefine = precedingText.trim()
            val instruction = "Please rewrite or expand the following text so that the output is exactly or approximately $count words long."

            isProcessingTextTransform = true
            softHapticPulse(isCompletion = false)
            startInlineSpinner(precedingText, sourceNode)
            sourceNode.recycle()

            serviceScope.launch {
                val result = GeminiTextHelper.transformText(
                    apiKey = textAssistantConfig.apiKey,
                    modelName = textAssistantConfig.modelName,
                    inputText = inputTextToRefine,
                    instruction = instruction,
                    context = this@NotchAccessibilityService
                )

                withContext(Dispatchers.Main) {
                    stopInlineSpinner()

                    result.onSuccess { generatedText ->
                        val newText = generatedText
                        lastReplacedText = newText
                        lastReplacedTime = System.currentTimeMillis()

                        val targetNode = findActiveEditableNode()
                        replaceTextInTargetNode(targetNode, newText)
                        softHapticPulse(isCompletion = true)
                        targetNode?.recycle()
                    }.onFailure { error ->
                        Log.e(TAG, "Gemini transform failed for numeric trigger", error)
                        val targetNode = findActiveEditableNode()
                        replaceTextInTargetNode(targetNode, precedingText)
                        targetNode?.recycle()
                        Toast.makeText(this@NotchAccessibilityService, "AI Assistant: ${error.localizedMessage ?: "Failed"}", Toast.LENGTH_LONG).show()
                    }
                    handler.postDelayed({ isProcessingTextTransform = false }, 600L)
                }
            }
            return true
        }
    }

    private fun handleEditingCommands(text: String, prefix: String, sourceNode: AccessibilityNodeInfo): Boolean {
        // Check for ?translate:xx first (e.g. ?translate:es, ?translate:fr, ?translate:de, ?translate:en)
        val translateRegex = Regex("${Pattern.quote(prefix)}translate:([a-zA-Z]{2,5})[\\s,.:;!?\\n\\t]*$", RegexOption.IGNORE_CASE)
        val translateMatch = translateRegex.find(text)
        if (translateMatch != null) {
            val langCode = translateMatch.groupValues[1].lowercase()
            val precedingText = text.substring(0, translateMatch.range.first).trim()
            if (precedingText.isNotEmpty()) {
                isProcessingTextTransform = true
                previousTextBeforeReplacement = precedingText
                softHapticPulse(isCompletion = false)
                startInlineSpinner(precedingText, sourceNode)
                sourceNode.recycle()

                serviceScope.launch {
                    val result = GeminiTextHelper.transformText(
                        apiKey = textAssistantConfig.apiKey,
                        modelName = textAssistantConfig.modelName,
                        inputText = precedingText,
                        instruction = "Translate this text accurately into language code '$langCode'. Output ONLY the translated text without quotes or explanations.",
                        context = this@NotchAccessibilityService
                    )
                    withContext(Dispatchers.Main) {
                        stopInlineSpinner()
                        result.onSuccess { translated ->
                            lastReplacedText = translated
                            lastReplacedTime = System.currentTimeMillis()
                            val target = findActiveEditableNode()
                            replaceTextInTargetNode(target, translated)
                            softHapticPulse(isCompletion = true)
                            target?.recycle()
                        }.onFailure {
                            val target = findActiveEditableNode()
                            replaceTextInTargetNode(target, precedingText)
                            target?.recycle()
                        }
                        handler.postDelayed({ isProcessingTextTransform = false }, 500L)
                    }
                }
                return true
            }
        }

        val commandRegex = Regex("${Pattern.quote(prefix)}(replace|undo|copy|c|paste|v|cut|x|all|select|sel|clear|cls)[\\s,.:;!?\\n\\t]*$", RegexOption.IGNORE_CASE)
        val matchResult = commandRegex.find(text) ?: return false

        val command = matchResult.groupValues[1].lowercase()
        val precedingText = text.substring(0, matchResult.range.first)

        isProcessingTextTransform = true
        replaceTextInTargetNode(sourceNode, precedingText)
        softHapticPulse(isCompletion = true)

        val selStart = sourceNode.textSelectionStart
        val selEnd = sourceNode.textSelectionEnd
        val hasSelection = selStart >= 0 && selEnd >= 0 && selStart != selEnd

        when (command) {
            "replace" -> {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
                if (clipText.isNotEmpty()) {
                    previousTextBeforeReplacement = precedingText
                    replaceTextInTargetNode(sourceNode, clipText)
                }
            }
            "undo" -> {
                val toRestore = previousTextBeforeReplacement
                if (!toRestore.isNullOrEmpty()) {
                    previousTextBeforeReplacement = precedingText
                    replaceTextInTargetNode(sourceNode, toRestore)
                }
            }
            "copy", "c" -> {
                if (hasSelection) {
                    sourceNode.performAction(AccessibilityNodeInfo.ACTION_COPY)
                } else {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = ClipData.newPlainText("Copied Text", precedingText)
                    clipboard.setPrimaryClip(clip)
                }
            }
            "paste", "v" -> {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
                if (clipText.isNotEmpty()) {
                    val newText = if (precedingText.isNotEmpty()) "$precedingText $clipText" else clipText
                    replaceTextInTargetNode(sourceNode, newText)
                } else {
                    sourceNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                }
            }
            "cut", "x" -> {
                if (hasSelection) {
                    sourceNode.performAction(AccessibilityNodeInfo.ACTION_CUT)
                } else {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = ClipData.newPlainText("Cut Text", precedingText)
                    clipboard.setPrimaryClip(clip)
                    replaceTextInTargetNode(sourceNode, "")
                }
            }
            "all", "select", "sel" -> {
                val arguments = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, precedingText.length)
                }
                sourceNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
            }
            "clear", "cls" -> {
                replaceTextInTargetNode(sourceNode, "")
            }
        }

        handler.postDelayed({ isProcessingTextTransform = false }, 400L)
        sourceNode.recycle()
        return true
    }

    private fun startInlineSpinner(initialText: String, initialNode: AccessibilityNodeInfo) {
        inlineSpinnerJob?.cancel()
        
        // Initial set before coroutine starts
        val firstText = "$initialText ${spinnerFrames[0]}"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, firstText)
        }
        initialNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        
        inlineSpinnerJob = serviceScope.launch {
            var frameIndex = 1
            while (isActive) {
                delay(120)
                val currentFrame = spinnerFrames[frameIndex % spinnerFrames.size]
                val spinnerText = "$initialText $currentFrame"
                val targetNode = findActiveEditableNode()
                if (targetNode != null) {
                    val updateArgs = Bundle().apply {
                        putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            spinnerText
                        )
                    }
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, updateArgs)
                    
                    val selectionArgs = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, spinnerText.length)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, spinnerText.length)
                    }
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectionArgs)
                    targetNode.recycle()
                }
                frameIndex++
            }
        }
    }

    private fun stopInlineSpinner() {
        inlineSpinnerJob?.cancel()
        inlineSpinnerJob = null
    }

    private fun findActiveEditableNode(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        try {
            // 1. Search focused input
            val focusedInput = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focusedInput != null && focusedInput.isEditable) {
                return focusedInput
            }
            focusedInput?.recycle()

            // 2. Search focused accessibility node
            val focusedA11y = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            if (focusedA11y != null && focusedA11y.isEditable) {
                return focusedA11y
            }
            focusedA11y?.recycle()

            // 3. Search tree hierarchy recursively for editable node
            val recursiveResult = findEditableNodeInHierarchy(root)
            if (recursiveResult != null) {
                return recursiveResult
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error finding active editable node", e)
        }
        return null
    }

    private fun findEditableNodeInHierarchy(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && (node.isFocused || node.isSelected)) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableNodeInHierarchy(child)
            child.recycle()
            if (found != null) {
                return found
            }
        }
        if (node.isEditable) {
            return AccessibilityNodeInfo.obtain(node)
        }
        return null
    }

    private fun replaceTextInTargetNode(targetNode: AccessibilityNodeInfo?, newText: String) {
        if (targetNode == null) {
            copyToClipboardDirectly(newText)
            return
        }

        try {
            // 1. Attempt standard ACTION_SET_TEXT
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    newText
                )
            }
            val setTextSuccess = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (setTextSuccess) {
                val selectionArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newText.length)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newText.length)
                }
                targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectionArgs)
            }

            // 2. Fallback for messaging apps that suppress ACTION_SET_TEXT (WhatsApp, Signal, Telegram)
            if (!setTextSuccess) {
                performClipboardPasteReplacement(targetNode, newText)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error replacing text in node, executing clipboard fallback", e)
            performClipboardPasteReplacement(targetNode, newText)
        }
    }

    private fun performClipboardPasteReplacement(node: AccessibilityNodeInfo, text: String) {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("Swiftslate Text", text)
            clipboard.setPrimaryClip(clip)

            // Dispatch Paste
            val pasteSuccess = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (!pasteSuccess) {
                Toast.makeText(this, "AI text copied to clipboard! Long-press to paste.", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Paste replacement failed", e)
            copyToClipboardDirectly(text)
        }
    }

    private fun copyToClipboardDirectly(text: String) {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("Swiftslate AI", text)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, "AI text copied to clipboard!", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {}
    }

    private fun softHapticPulse(isCompletion: Boolean = false) {
        if (!textAssistantConfig.hapticFeedback) return
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val effect = if (isCompletion) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                } else {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                }
                vibrator.vibrate(effect)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val duration = if (isCompletion) 16L else 10L
                val amplitude = if (isCompletion) 120 else 60
                vibrator.vibrate(VibrationEffect.createOneShot(duration, amplitude))
            } else {
                vibrator.vibrate(if (isCompletion) 16L else 10L)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Soft haptic error", e)
        }
    }

    override fun onInterrupt() {
        Log.d(TAG, "Service Interrupted")
        stopContinuousHoldAction()
        stopInlineSpinner()
    }

    override fun onDestroy() {
        watchCalls(false)
        super.onDestroy()
        GameMode.active = false
        com.example.service.wallpaper.LiveWallpaperGate.reset()
        try { notesOverlay.destroy() } catch (_: Exception) {}
        isRunning = false
        if (instance == this) {
            instance = null
        }
        handler.removeCallbacks(previewTimeoutRunnable)
        previewEnabled = false
        previewHolders.values.forEach { try { windowManager.removeView(it.container) } catch (_: Exception) {} }
        previewHolders.clear()
        
        if (::appPrefs.isInitialized) {
            appPrefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        }

        stopContinuousHoldAction()
        stopInlineSpinner()
        handler.removeCallbacksAndMessages(null)
        autoClickEngine?.destroy()
        autoClickEngine = null
        removeOverlay()
        removeSideDeckHandle()
        sideDeckDragInProgress = false
        removeSideDeckPanel()
        
        try {
            unregisterReceiver(stopRecordingReceiver)
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering receiver", e)
        }

        try {
            unregisterReceiver(nightSaverReceiver)
            QuietHours.prefs(this).unregisterOnSharedPreferenceChangeListener(nightSaverPrefsListener)
        } catch (_: Exception) {}
        try { unregisterReceiver(lockStateReceiver) } catch (_: Exception) {}

        // Release recorders & cameras
        try { stopBackCameraRecord() } catch (_: Exception) {}
        try { stopFrontCameraRecord() } catch (_: Exception) {}

        serviceScope.cancel()
        Log.d(TAG, "Service Destroyed")
    }

    private fun cancelAreaCallbacks(area: NotchArea) {
        area.longPressRunnable?.let { handler.removeCallbacks(it) }
        area.swipeHoldRunnable?.let { handler.removeCallbacks(it) }
        area.pendingTapRunnable?.let { handler.removeCallbacks(it) }
        area.longPressRunnable = null
        area.swipeHoldRunnable = null
        area.pendingTapRunnable = null
    }

    private fun removeOverlay() {
        stopContinuousHoldAction()
        notchAreas.forEach { area ->
            cancelAreaCallbacks(area)
            area.container?.let { container ->
                try {
                    windowManager.removeView(container)
                } catch (e: Exception) {
                    Log.e(TAG, "Error removing overlay", e)
                }
            }
            area.container = null
            area.view = null
        }
        notchAreas.clear()
    }

    private fun allAreaGeometries(): List<NotchAreaGeometry> =
        listOf(notchConfig.toAreaGeometry()) + extraAreaGeometries

    private fun areaWidthPx(g: NotchAreaGeometry, density: Float): Int =
        (g.widthDp * density).toInt().coerceAtLeast(60)

    private fun areaHeightPx(g: NotchAreaGeometry, density: Float): Int =
        (g.heightDp * density).toInt().coerceAtLeast(24)

    private fun updateOverlay() {
        if (notchSuspended()) {
            // Night Battery Saver / Game Mode: no overlay window
            removeOverlay()
            return
        }

        val geometries = allAreaGeometries()

        // Nothing changed (e.g. only haptics were edited): keep the existing windows
        if (notchAreas.size == geometries.size &&
            notchAreas.indices.all { notchAreas[it].geometry == geometries[it] && notchAreas[it].container != null }
        ) {
            return
        }

        // Remove previous overlays before re-attaching
        removeOverlay()

        val density = resources.displayMetrics.density

        geometries.forEach { geometry ->
            val area = NotchArea(geometry)

            val layoutParams = WindowManager.LayoutParams().apply {
                width = areaWidthPx(geometry, density)
                height = areaHeightPx(geometry, density)
                type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                format = PixelFormat.TRANSLUCENT
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = (geometry.xOffsetDp * density).toInt()
                y = (geometry.yOffsetDp * density).toInt()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }

            val newContainer = object : FrameLayout(this) {
                init {
                    isClickable = true
                    isFocusable = false
                    clipChildren = false
                    clipToPadding = false
                }

                override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                    if (isOverlayHidden) return false
                    handleGestureTouchEvent(area, ev)
                    return true
                }
            }

            // Invisible touch surface used for the small press-feedback animation
            val touchView = View(this)
            newContainer.addView(
                touchView,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            )
            area.view = touchView

            try {
                windowManager.addView(newContainer, layoutParams)
                area.container = newContainer
                notchAreas.add(area)
                Log.d(TAG, "Notch area ${geometry.id} added: w=${layoutParams.width} h=${layoutParams.height} x=${layoutParams.x} y=${layoutParams.y}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to add notch area ${geometry.id} overlay window", e)
            }
        }
        updateOverlayVisibility()
        refreshPositionPreview()
    }

    private fun handleGestureTouchEvent(area: NotchArea, event: MotionEvent): Boolean {
        if (isOverlayHidden || inPhoneCall()) {
            return false
        }
        val view = area.view ?: return false
        val areaId = area.geometry.id
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                area.startX = event.rawX
                area.startY = event.rawY
                area.isLongPressed = false
                area.isSwipeHoldTriggered = false
                area.isSwipeDownTriggered = false
                area.currentSwipeHoldDirection = null
                stopContinuousHoldAction()

                // Visual touch scale bounce feedback
                view.animate()
                    .scaleX(1.10f)
                    .scaleY(1.10f)
                    .setDuration(120)
                    .setInterpolator(OvershootInterpolator(1.2f))
                    .start()

                area.swipeHoldRunnable?.let { handler.removeCallbacks(it) }
                area.swipeHoldRunnable = null

                area.longPressRunnable?.let { handler.removeCallbacks(it) }
                area.longPressRunnable = Runnable {
                    area.isLongPressed = true
                    vibrateFeedback()
                    view.animate()
                        .scaleX(1.20f)
                        .scaleY(1.20f)
                        .setDuration(100)
                        .withEndAction {
                            view.animate().scaleX(1.10f).scaleY(1.10f).setDuration(100).start()
                        }
                        .start()
                    triggerGestureAction(areaId, "LONG_PRESS")
                }
                handler.postDelayed(area.longPressRunnable!!, 500)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (area.isSwipeHoldTriggered || area.isSwipeDownTriggered) return true

                val deltaX = event.rawX - area.startX
                val deltaY = event.rawY - area.startY

                view.translationX = (deltaX * 0.35f).coerceIn(-45f, 45f)

                // Pull down from the notch: open the notification shade right away, while the finger is still
                // moving. This overlay sits on top of the status bar and swallows the touch, so the system's own
                // pull-down never saw it, which is why the shade only opened "sometimes". Waiting for the finger to
                // lift was also fragile: a slow start fired the long-press first and the swipe was dropped.
                if (!area.isLongPressed && deltaY > swipeThreshold && deltaY > abs(deltaX) * 1.2f) {
                    area.isSwipeDownTriggered = true
                    area.longPressRunnable?.let { handler.removeCallbacks(it) }
                    area.swipeHoldRunnable?.let { handler.removeCallbacks(it) }
                    area.swipeHoldRunnable = null
                    area.currentSwipeHoldDirection = null
                    onNotchSwipeDown(areaId)
                    return true
                }

                if (abs(deltaX) > swipeThreshold || abs(deltaY) > swipeThreshold) {
                    area.longPressRunnable?.let { handler.removeCallbacks(it) }

                    if (abs(deltaX) > abs(deltaY) && abs(deltaX) > swipeThreshold) {
                        val direction = if (deltaX > 0) "SWIPE_RIGHT_AND_HOLD" else "SWIPE_LEFT_AND_HOLD"
                        if (area.currentSwipeHoldDirection != direction && !area.isSwipeHoldTriggered) {
                            area.currentSwipeHoldDirection = direction
                            area.swipeHoldRunnable?.let { handler.removeCallbacks(it) }
                            area.swipeHoldRunnable = Runnable {
                                area.isSwipeHoldTriggered = true
                                view.animate().scaleX(1.20f).scaleY(1.20f).setDuration(120).start()
                                triggerGestureAction(areaId, direction)
                            }
                            handler.postDelayed(area.swipeHoldRunnable!!, swipeHoldTimeout)
                        }
                    } else {
                        if (!area.isSwipeHoldTriggered) {
                            area.swipeHoldRunnable?.let { handler.removeCallbacks(it) }
                            area.swipeHoldRunnable = null
                            area.currentSwipeHoldDirection = null
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                view.animate()
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()

                stopContinuousHoldAction()
                area.longPressRunnable?.let { handler.removeCallbacks(it) }
                area.swipeHoldRunnable?.let { handler.removeCallbacks(it) }

                if (area.isSwipeDownTriggered) {
                    // already handled while moving
                    area.isSwipeDownTriggered = false
                } else if (area.isSwipeHoldTriggered) {
                    area.isSwipeHoldTriggered = false
                    area.currentSwipeHoldDirection = null
                } else if (!area.isLongPressed) {
                    val deltaX = event.rawX - area.startX
                    val deltaY = event.rawY - area.startY

                    if (abs(deltaX) > swipeThreshold && abs(deltaX) > abs(deltaY)) {
                        if (deltaX > 0) {
                            triggerGestureAction(areaId, "SWIPE_RIGHT")
                        } else {
                            triggerGestureAction(areaId, "SWIPE_LEFT")
                        }
                    } else if (abs(deltaY) > swipeThreshold && abs(deltaY) > abs(deltaX)) {
                        if (deltaY > 0) {
                            triggerGestureAction(areaId, "SWIPE_DOWN")
                        } else {
                            triggerGestureAction(areaId, "SWIPE_UP")
                        }
                    } else if (abs(deltaX) <= swipeThreshold && abs(deltaY) <= swipeThreshold) {
                        val currentTime = System.currentTimeMillis()
                        if (currentTime - area.lastTapUpTime < multiTapTimeout) {
                            area.tapCount++
                        } else {
                            area.tapCount = 1
                        }
                        area.lastTapUpTime = currentTime

                        area.pendingTapRunnable?.let { handler.removeCallbacks(it) }

                        // Only wait for extra taps when a double/triple tap action actually exists;
                        // otherwise the tap fires immediately instead of after the multi-tap window.
                        val hasDoubleTap = gestureActions[NotchAreas.actionKey(areaId, "DOUBLE_TAP")]
                            ?.let { it.actionType != "NONE" } == true
                        val hasTripleTap = gestureActions[NotchAreas.actionKey(areaId, "TRIPLE_TAP")]
                            ?.let { it.actionType != "NONE" } == true

                        if (area.tapCount >= 3) {
                            area.tapCount = 0
                            area.pendingTapRunnable = null
                            triggerGestureAction(areaId, "TRIPLE_TAP")
                        } else if (area.tapCount == 1 && !hasDoubleTap && !hasTripleTap) {
                            area.tapCount = 0
                            area.pendingTapRunnable = null
                            triggerGestureAction(areaId, "SINGLE_TAP")
                        } else if (area.tapCount == 2 && !hasTripleTap) {
                            area.tapCount = 0
                            area.pendingTapRunnable = null
                            triggerGestureAction(areaId, "DOUBLE_TAP")
                        } else {
                            val currentCount = area.tapCount
                            area.pendingTapRunnable = Runnable {
                                if (currentCount == 2) {
                                    triggerGestureAction(areaId, "DOUBLE_TAP")
                                } else if (currentCount == 1) {
                                    val singleTapAction = gestureActions[NotchAreas.actionKey(areaId, "SINGLE_TAP")]
                                    if (singleTapAction != null && singleTapAction.actionType != "NONE") {
                                        triggerGestureAction(areaId, "SINGLE_TAP")
                                    }
                                }
                                area.tapCount = 0
                                area.pendingTapRunnable = null
                            }
                            handler.postDelayed(area.pendingTapRunnable!!, multiTapTimeout)
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                view.animate()
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(180)
                    .setInterpolator(DecelerateInterpolator())
                    .start()

                stopContinuousHoldAction()
                cancelAreaCallbacks(area)
                area.isSwipeHoldTriggered = false
                area.isSwipeDownTriggered = false
                area.currentSwipeHoldDirection = null
                area.tapCount = 0
                return true
            }
        }
        return false
    }

    /**
     * A pull-down on a notch area. If the user mapped an action to "swipe down" it runs; otherwise the notification
     * shade opens, which is what a pull-down from the top is expected to do.
     */
    private fun onNotchSwipeDown(areaId: Int) {
        val custom = gestureActions[NotchAreas.actionKey(areaId, "SWIPE_DOWN")]
        if (custom != null && custom.actionType != "NONE") {
            triggerGestureAction(areaId, "SWIPE_DOWN")
            return
        }
        vibrateFeedback()
        performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    }

    private fun isContinuousAction(actionType: String): Boolean {
        return actionType == "VOLUME_UP" ||
                actionType == "VOLUME_DOWN" ||
                actionType == "BRIGHTNESS_UP" ||
                actionType == "BRIGHTNESS_DOWN"
    }

    private fun isHoldGesture(gestureName: String): Boolean {
        return gestureName == "LONG_PRESS" ||
                gestureName == "SWIPE_LEFT_AND_HOLD" ||
                gestureName == "SWIPE_RIGHT_AND_HOLD"
    }

    private fun startContinuousHoldAction(actionEntity: GestureActionEntity) {
        stopContinuousHoldAction()
        holdActionStartTime = System.currentTimeMillis()

        val runnable = object : Runnable {
            override fun run() {
                // Execute repeating action step
                executeAction(actionEntity)
                vibrateFeedback()

                // Slowly speed up over 1 second (1000ms)
                val elapsed = (System.currentTimeMillis() - holdActionStartTime).coerceIn(0L, 1000L)
                val progress = elapsed / 1000f // 0.0 at start -> 1.0 after 1 second

                // Starts at 300ms interval, smoothly accelerates down to 60ms interval over 1 sec
                val nextDelay = (300L - (progress * (300L - 60L))).toLong().coerceIn(60L, 300L)

                handler.postDelayed(this, nextDelay)
            }
        }
        continuousHoldRunnable = runnable
        // First repeat step occurs after 300ms
        handler.postDelayed(runnable, 300L)
    }

    private fun stopContinuousHoldAction() {
        continuousHoldRunnable?.let {
            handler.removeCallbacks(it)
        }
        continuousHoldRunnable = null
    }

    private fun triggerGestureAction(areaId: Int, gestureName: String) {
        val actionEntity = gestureActions[NotchAreas.actionKey(areaId, gestureName)] ?: return
        if (actionEntity.actionType == "NONE") return

        Log.d(TAG, "Triggering gesture: area $areaId $gestureName -> ${actionEntity.actionType}")
        vibrateFeedback()

        // Increment stats in background
        serviceScope.launch {
            repository.incrementStat(gestureName)
        }

        executeAction(actionEntity)

        // If it is a hold gesture and mapped to continuous actions (volume up/down, brightness up/down),
        // trigger again and again with accelerating speed over 2 seconds
        if (isHoldGesture(gestureName) && isContinuousAction(actionEntity.actionType)) {
            startContinuousHoldAction(actionEntity)
        }
    }

    internal fun executeAction(action: GestureActionEntity) {
        when (action.actionType) {
            "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "RECENTS" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "NOTIFICATIONS" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "QUICK_SETTINGS" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "SCREENSHOT" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                } else {
                    handler.post {
                        Toast.makeText(this, "Screenshot requires Android 9 (Pie) or higher", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            "FLASHLIGHT" -> toggleFlashlight()
            "MEDIA_PLAY_PAUSE" -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "MEDIA_NEXT" -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            "MEDIA_PREVIOUS" -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "SPY_CAM_BACK" -> toggleBackCameraRecord()
            "SPY_CAM_FRONT" -> toggleFrontCameraRecord()
            "VOLUME_UP" -> adjustVolume(AudioManager.ADJUST_RAISE)
            "VOLUME_DOWN" -> adjustVolume(AudioManager.ADJUST_LOWER)
            "BRIGHTNESS_UP" -> adjustBrightness(8)
            "BRIGHTNESS_DOWN" -> adjustBrightness(-8)
            "CUSTOM_BRIGHTNESS" -> setCustomBrightness(action.extraValue?.toIntOrNull() ?: 50)
            "LAUNCH_APP" -> launchApp(action.packageToLaunch)
            "SHORTCUT" -> launchShortcut(action)
            "OPEN_URL" -> openWebLink(action.extraValue)
            "OPEN_NOTES" -> handler.post { notesOverlay.toggle() }
            "QUICK_DIAL" -> quickDial(action.extraValue)
            "TEMP_LOCK_WALLPAPER" -> startTempLockWallpaper(action.extraValue)
            "TOGGLE_NOTCH" -> toggleNotchGestures()
            "TOGGLE_SIDE_DECK" -> toggleAppFeature("SIDE_DECK")
            "TOGGLE_OTP" -> toggleAppFeature("OTP")
            "TOGGLE_TEXT_ASSISTANT" -> toggleAppFeature("TEXT_ASSISTANT")
            "TOGGLE_EQUALIZER" -> toggleEqualizerAction()
            "WALLPAPER_CHANGER_TOGGLE" -> toggleWallpaperChangerAction()
            "LIVE_WALLPAPER_NEXT" -> nextLiveWallpaperAction()
            "STOP_SPY_CAM" -> stopSpyCamAction()
            "AUTOCLICK_MENU_TOGGLE" -> toggleAutoClickFloatingMenu()
            "AUTOCLICK_TOGGLE" -> toggleAutoClick()
            "AUTOCLICK_START" -> autoClickEngine?.start()
            "AUTOCLICK_STOP" -> autoClickEngine?.stop()
            "WIDGET_PRESET" -> {
                val extra = action.extraValue
                serviceScope.launch(Dispatchers.IO) {
                    com.example.widget.WidgetPresetStore.applyAction(applicationContext, extra)
                }
            }
            "WALLPAPER_NEXT" -> cycleWallpaperAction("NEXT")
            "WALLPAPER_PREVIOUS" -> cycleWallpaperAction("PREV")
            "WALLPAPER_RANDOM" -> cycleWallpaperAction("RANDOM")
            "WALLPAPER_HOME_NEXT" -> cycleWallpaperAction("NEXT", screenType = "HOME")
            "WALLPAPER_LOCK_NEXT" -> cycleWallpaperAction("NEXT", screenType = "LOCK")
            "WALLPAPER_IMAGES_NEXT" -> cycleWallpaperAction("NEXT", sourceFilter = "IMAGES_ONLY")
            "WALLPAPER_FOLDER_NEXT" -> cycleWallpaperAction("NEXT", sourceFilter = "FOLDER_ONLY")
            else -> {}
        }
    }

    private fun toastOnMain(message: String, long: Boolean = false) {
        handler.post { Toast.makeText(this, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() }
    }

    /** Same as the "Notch" quick tile: turns every notch gesture area on or off. */
    private fun toggleNotchGestures() {
        val newState = !appPrefs.getBoolean("notch_master_toggle", true)
        appPrefs.edit().putBoolean("notch_master_toggle", newState).apply()
        toastOnMain(if (newState) "Notch gestures are on" else "Notch gestures are off")
    }

    /** Same as the Side Deck, Code Detector and Text Assistant quick tiles: flips the feature on or off. */
    private fun toggleAppFeature(feature: String) {
        serviceScope.launch(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(applicationContext)
            val name: String
            val enabled: Boolean
            when (feature) {
                "SIDE_DECK" -> {
                    val dao = db.sideDeckConfigDao()
                    val config = dao.getConfigDirect() ?: return@launch
                    enabled = !config.enabled
                    dao.insertOrUpdateConfig(config.copy(enabled = enabled))
                    name = "Side Deck"
                }
                "OTP" -> {
                    val dao = db.codeDetectionDao()
                    val config = dao.getConfigDirect() ?: return@launch
                    enabled = !config.enabled
                    dao.insertOrUpdateConfig(config.copy(enabled = enabled))
                    name = "Code Detector"
                }
                else -> {
                    val dao = db.textAssistantDao()
                    val config = dao.getConfigDirect() ?: return@launch
                    enabled = !config.enabled
                    dao.insertOrUpdateConfig(config.copy(enabled = enabled))
                    name = "Text Assistant"
                }
            }
            toastOnMain(if (enabled) "$name is on" else "$name is off")
        }
    }

    private fun toggleEqualizerAction() {
        try {
            val appContext = applicationContext
            com.example.service.audio.EqualizerController.init(appContext)
            com.example.service.audio.EqualizerController.toggle(appContext)
            val on = com.example.service.audio.EqualizerController.state.value.enabled
            toastOnMain(if (on) "Equalizer is on" else "Equalizer is off")
        } catch (e: Exception) {
            Log.e(TAG, "Equalizer toggle failed", e)
        }
    }

    /** Same as the "Wallpaper Changer" quick tile. */
    private fun toggleWallpaperChangerAction() {
        serviceScope.launch {
            val appContext = applicationContext
            if (com.example.service.wallpaper.DefaultWallpaperManager.isPaused(appContext)) {
                com.example.service.wallpaper.DefaultWallpaperManager.resumeAll(appContext)
                toastOnMain("Wallpaper changer is on")
            } else {
                val applied = com.example.service.wallpaper.DefaultWallpaperManager.disableAndApplyDefaults(appContext)
                toastOnMain(
                    if (applied) "Wallpaper changer is off. Default wallpapers applied."
                    else "Wallpaper changer is off. Choose default Home and Lock wallpapers in the Wallpaper screen to apply them.",
                    long = true
                )
            }
        }
    }

    /** Same as the "Live Wallpaper" quick tile: switches to the next live wallpaper. */
    private fun nextLiveWallpaperAction() {
        val appContext = applicationContext
        if (com.example.service.wallpaper.DefaultWallpaperManager.isPaused(appContext)) {
            toastOnMain("Wallpaper changer is off. Turn it on first.", long = true)
            return
        }
        try {
            val next = LiveWallpaperManager.cycleNextLiveWallpaper(appContext)
            val wm = android.app.WallpaperManager.getInstance(appContext)
            if (wm.wallpaperInfo?.packageName != packageName) {
                toastOnMain("Live wallpaper set to ${next.title}. Confirm \"Set wallpaper\" to use it.", long = true)
                startActivity(
                    Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
                        putExtra(
                            android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                            android.content.ComponentName(appContext, com.example.service.wallpaper.SkyLiveWallpaperService::class.java)
                        )
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            } else {
                toastOnMain("Live wallpaper changed to ${next.title}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Live wallpaper change failed", e)
            toastOnMain("Could not change the live wallpaper")
        }
    }

    /** Same as the "Stop Recording" quick tile. */
    private fun stopSpyCamAction() {
        if (NotchAccessibilityService.isSilentRecording) {
            if (NotchAccessibilityService.stopSilentRecording(this)) {
                toastOnMain("Recording stopped and saved")
            }
        } else {
            toastOnMain("No silent recording is running")
        }
    }

    /** Calls the contact chosen for this gesture (dials directly when the phone permission is granted, else opens the dialer). */
    private fun quickDial(number: String?) {
        val clean = number?.trim().orEmpty()
        if (clean.isEmpty()) {
            handler.post { Toast.makeText(this, "No contact selected for this gesture", Toast.LENGTH_SHORT).show() }
            return
        }
        val canCall = checkSelfPermission(android.Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        try {
            val intent = Intent(
                if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL,
                Uri.fromParts("tel", clean, null)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Quick dial failed", e)
            handler.post { Toast.makeText(this, "Could not start the call", Toast.LENGTH_SHORT).show() }
        }
    }

    /** Shows the chosen picture on the lock screen for 2 minutes, then brings the old lock screen back. */
    private fun startTempLockWallpaper(imagePath: String?) {
        serviceScope.launch {
            val error = TempLockWallpaper.start(this@NotchAccessibilityService, imagePath)
            if (error != null) {
                Toast.makeText(this@NotchAccessibilityService, error, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this@NotchAccessibilityService, "Lock wallpaper changed for 2 minutes", Toast.LENGTH_SHORT).show()
                scheduleTempLockRestoreCheck()
            }
        }
    }

    /** In-process timer for the way back (a WorkManager timer is the backup if the service restarts). */
    private fun scheduleTempLockRestoreCheck() {
        tempLockRestoreRunnable?.let { handler.removeCallbacks(it) }
        tempLockRestoreRunnable = null
        if (!TempLockWallpaper.isActive(this)) return
        val delayMs = TempLockWallpaper.remainingMs(this)
        val runnable = Runnable {
            serviceScope.launch(Dispatchers.IO) { TempLockWallpaper.restoreNow(this@NotchAccessibilityService) }
        }
        tempLockRestoreRunnable = runnable
        handler.postDelayed(runnable, delayMs + 500L)
    }

    /** Opens the web link set for a gesture in the phone's default browser. */
    private fun openWebLink(url: String?) {
        if (!WebLinkHelper.open(this, url)) {
            handler.post {
                val msg = if (WebLinkHelper.normalize(url) == null) {
                    "No valid web link is set for this gesture"
                } else {
                    "No browser found to open the link"
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun cycleWallpaperAction(
        direction: String,
        screenType: String? = null,
        sourceFilter: String? = null
    ) {
        if (com.example.service.wallpaper.DefaultWallpaperManager.isPaused(this)) {
            Toast.makeText(this, "Wallpaper changer is OFF (turn it on with the Wallpaper Changer tile)", Toast.LENGTH_SHORT).show()
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            val rule = WallpaperRules.load(this@NotchAccessibilityService, WallpaperRules.TRIGGER_GESTURE)
            val target = screenType ?: rule.target

            val wallpaperManager = try { WallpaperManager.getInstance(this@NotchAccessibilityService) } catch (_: Exception) { null }
            val isLiveActive = try { wallpaperManager?.wallpaperInfo != null } catch (_: Exception) { false }

            // A live wallpaper only runs on the Home screen, so it only takes over when the action is
            // allowed to touch Home and is not explicitly about static images / a folder.
            val useLive = isLiveActive && sourceFilter == null && target != WallpaperRules.TARGET_LOCK

            if (useLive) {
                // Live wallpaper is currently active on phone: cycle through configured live wallpapers & presets
                val newConfig = LiveWallpaperManager.cycleLiveWallpaper(
                    context = this@NotchAccessibilityService,
                    direction = direction
                )
                // "Both" rule: Home is live, so the Lock screen still gets its own static change.
                if (target == WallpaperRules.TARGET_BOTH) {
                    WallpaperWorker.applyRule(
                        context = this@NotchAccessibilityService,
                        trigger = WallpaperRules.TRIGGER_GESTURE,
                        direction = direction,
                        targetOverride = WallpaperRules.TARGET_LOCK,
                        sourceOverride = sourceFilter
                    )
                }
                withContext(Dispatchers.Main) {
                    vibrateFeedback()
                    Toast.makeText(
                        this@NotchAccessibilityService,
                        "Live Wallpaper: ${newConfig.title}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                // Static wallpaper: change the screen(s) chosen in the Wallpaper rules.
                val changed = WallpaperWorker.applyRule(
                    context = this@NotchAccessibilityService,
                    trigger = WallpaperRules.TRIGGER_GESTURE,
                    direction = direction,
                    targetOverride = screenType,
                    sourceOverride = sourceFilter
                )
                withContext(Dispatchers.Main) {
                    if (changed) {
                        vibrateFeedback()
                    } else {
                        Toast.makeText(
                            this@NotchAccessibilityService,
                            "No wallpapers selected for this screen in Wallpaper Changer. Add images or a folder for it first.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    private fun canWriteSettings(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.System.canWrite(this)
        } else {
            true
        }
    }

    private fun promptWriteSettingsPermission() {
        handler.post {
            Toast.makeText(
                this,
                "Please allow 'Modify system settings' for SkY Touch to control brightness",
                Toast.LENGTH_LONG
            ).show()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Cannot launch write settings", e)
            }
        }
    }

    private fun adjustBrightness(deltaPercent: Int) {
        if (!canWriteSettings()) {
            promptWriteSettingsPermission()
            return
        }
        try {
            val currentBrightness = try {
                Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            } catch (e: Exception) {
                128
            }
            val deltaValue = (deltaPercent * 255) / 100
            val newBrightness = (currentBrightness + deltaValue).coerceIn(15, 255)

            try {
                Settings.System.putInt(
                    contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
            } catch (_: Exception) {}

            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, newBrightness)
            val percent = (newBrightness * 100) / 255
            handler.post {
                val symbol = if (deltaPercent > 0) "+" else "-"
                brightnessToast?.cancel()
                brightnessToast = Toast.makeText(this, "$symbol Brightness: $percent%", Toast.LENGTH_SHORT)
                brightnessToast?.show()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error adjusting brightness", e)
        }
    }

    private fun setCustomBrightness(percent: Int) {
        if (!canWriteSettings()) {
            promptWriteSettingsPermission()
            return
        }
        try {
            val safePercent = percent.coerceIn(5, 100)
            val newBrightness = ((safePercent * 255) / 100).coerceIn(15, 255)

            try {
                Settings.System.putInt(
                    contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
            } catch (_: Exception) {}

            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, newBrightness)
            handler.post {
                Toast.makeText(this, "Brightness set to $safePercent%", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error setting custom brightness", e)
        }
    }

    private fun launchShortcut(action: GestureActionEntity) {
        val extra = action.extraValue
        if (extra.isNullOrEmpty()) {
            handler.post {
                Toast.makeText(this, "No shortcut target found", Toast.LENGTH_SHORT).show()
            }
            return
        }
        try {
            when {
                extra == "SHORTCUT_SELFIE" -> {
                    val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                        putExtra("android.intent.extras.CAMERA_FACING", 1)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                }
                extra == "SHORTCUT_SEARCH" -> {
                    val intent = Intent(Intent.ACTION_WEB_SEARCH).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                }
                extra == "SHORTCUT_ALARM" -> {
                    val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                }
                extra == "SHORTCUT_EMAIL" -> {
                    val intent = Intent(Intent.ACTION_SENDTO).apply {
                        data = Uri.parse("mailto:")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                }
                extra == "SHORTCUT_WIFI" -> {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                }
                extra == "SHORTCUT_BLUETOOTH" -> {
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                }
                extra == "SHORTCUT_BATTERY" -> {
                    val intent = try {
                        Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
                    } catch (_: Exception) {
                        Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
                    }
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                }
                extra == "SHORTCUT_DISPLAY" -> {
                    startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                }
                extra == "SHORTCUT_SOUND" -> {
                    startActivity(Intent(Settings.ACTION_SOUND_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                }
                extra == "SHORTCUT_APPS" -> {
                    startActivity(Intent(Settings.ACTION_APPLICATION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                }
                else -> {
                    val intent = Intent.parseUri(extra, Intent.URI_INTENT_SCHEME).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        startActivity(intent)
                    } catch (se: SecurityException) {
                        val targetPkg = intent.`package` ?: intent.component?.packageName ?: action.packageToLaunch
                        if (targetPkg != null) {
                            val fallbackIntent = Intent(intent.action ?: Intent.ACTION_VIEW).apply {
                                data = intent.data
                                `package` = targetPkg
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            try {
                                startActivity(fallbackIntent)
                            } catch (_: Exception) {
                                val launchIntent = packageManager.getLaunchIntentForPackage(targetPkg)
                                if (launchIntent != null) {
                                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    startActivity(launchIntent)
                                } else {
                                    throw se
                                }
                            }
                        } else {
                            throw se
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error executing shortcut: $extra", e)
            handler.post {
                Toast.makeText(this, "Shortcut target is unavailable", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleFlashlight() {
        try {
            val cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.getOrNull(0)
            if (cameraId != null) {
                isFlashlightOn = !isFlashlightOn
                cameraManager.setTorchMode(cameraId, isFlashlightOn)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Flashlight error", e)
            handler.post {
                Toast.makeText(this, "Camera/Flashlight is currently busy or unavailable", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun sendMediaKey(keyCode: Int) {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val eventDown = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        val eventUp = KeyEvent(KeyEvent.ACTION_UP, keyCode)
        audioManager.dispatchMediaKeyEvent(eventDown)
        audioManager.dispatchMediaKeyEvent(eventUp)
    }

    private fun adjustVolume(direction: Int) {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            direction,
            AudioManager.FLAG_SHOW_UI
        )
    }

    private fun launchApp(packageName: String?) {
        if (packageName.isNullOrEmpty()) return
        try {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } else {
                handler.post {
                    Toast.makeText(this, "Application cannot be launched", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error launching app: $packageName", e)
        }
    }

    private fun vibrateFeedback() {
        if (notchConfig.vibrationStrength == 0) return
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        if (vibrator.hasVibrator()) {
            val duration = when (notchConfig.vibrationStrength) {
                1 -> 15L // Light
                2 -> 40L // Medium
                3 -> 85L // Heavy
                else -> 0L
            }
            if (duration > 0) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val amplitude = when (notchConfig.vibrationStrength) {
                        1 -> 80
                        2 -> 160
                        else -> 255
                    }
                    vibrator.vibrate(VibrationEffect.createOneShot(duration, amplitude))
                } else {
                    vibrator.vibrate(duration)
                }
            }
        }
    }

    // ==========================================
    // SIDE DECK FLOATING HANDLE & PANEL METHODS
    // ==========================================

    /** Real size of the screen right now (changes when the phone is rotated). */
    private fun deckScreenSize(): Pair<Int, Int> {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = windowManager.currentWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) return b.width() to b.height()
            }
        } catch (_: Exception) {}
        val m = resources.displayMetrics
        return m.widthPixels to m.heightPixels
    }

    private fun isLandscapeNow(): Boolean {
        val (w, h) = deckScreenSize()
        return w > h
    }

    /**
     * Top edge (y) of the trigger handle. In portrait it follows the position slider. In landscape the screen is
     * short, so the handle always sits about one third down from the top (the slider is for portrait).
     */
    private fun deckHandleY(handleHeightPx: Int): Int {
        val screenHeight = deckScreenSize().second
        val fraction = if (isLandscapeNow()) LANDSCAPE_HANDLE_CENTER else sideDeckConfig.yOffsetPercent
        return ((screenHeight * fraction) - handleHeightPx / 2f).toInt()
            .coerceIn(0, (screenHeight - handleHeightPx).coerceAtLeast(0))
    }

    private fun updateSideDeckHandle() {
        // On the lock screen the handle is simply not there (no setting for it)
        if (!sideDeckConfig.enabled || sideDeckSuspended() || isDeviceLocked()) {
            removeSideDeckHandle()
            closeSideDeckPanel()
            return
        }

        val displayMetrics = resources.displayMetrics
        val density = displayMetrics.density
        val widthPx = (sideDeckConfig.handleWidthDp * density).toInt().coerceIn(5, 80)
        val heightPx = (sideDeckConfig.handleHeightDp * density).toInt().coerceIn(40, 400)
        val blockBufferPx = if (sideDeckConfig.blockBackGesture) {
            (sideDeckConfig.backGestureBlockBufferDp * density).toInt().coerceIn(0, 80)
        } else {
            0
        }
        val totalTouchWidthPx = widthPx + blockBufferPx
        val isRight = sideDeckConfig.edge.uppercase() != "LEFT"
        val yPos = deckHandleY(heightPx)

        val currentParams = sideDeckHandleContainer?.layoutParams as? WindowManager.LayoutParams
        val handleEdgeMargin = (sideDeckConfig.handleEdgeDistanceDp * density).toInt()
        if (sideDeckHandleContainer != null && currentParams != null) {
            currentParams.width = totalTouchWidthPx
            currentParams.height = heightPx
            currentParams.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.TOP
            currentParams.x = handleEdgeMargin
            currentParams.y = yPos
            try {
                windowManager.updateViewLayout(sideDeckHandleContainer, currentParams)
                updateSideDeckHandleBackground()
                sideDeckHandleContainer?.let { updateSystemGestureExclusion(it) }
                return
            } catch (e: Exception) {
                Log.w(TAG, "Failed to update side deck handle layout, recreating", e)
                removeSideDeckHandle()
            }
        }

        val container = FrameLayout(this)
        val innerView = View(this)

        val layoutParams = WindowManager.LayoutParams().apply {
            width = totalTouchWidthPx
            height = heightPx
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            format = PixelFormat.TRANSLUCENT
            gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.TOP
            x = handleEdgeMargin
            y = yPos
        }

        val innerParams = FrameLayout.LayoutParams(widthPx, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        }
        container.addView(innerView, innerParams)
        sideDeckHandleContainer = container

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            container.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                updateSystemGestureExclusion(v)
            }
        }

        updateSideDeckHandleBackground()
        setupSideDeckHandleTouch(container)

        try {
            windowManager.addView(container, layoutParams)
            updateSystemGestureExclusion(container)
            updateOverlayVisibility()
        } catch (e: Exception) {
            Log.e(TAG, "Error adding side deck handle", e)
        }
    }

    private fun updateSystemGestureExclusion(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            view.post {
                try {
                    if (sideDeckConfig.enabled && sideDeckConfig.blockBackGesture && view.isAttachedToWindow) {
                        val w = view.width
                        val h = view.height
                        if (w > 0 && h > 0) {
                            val rect = Rect(0, 0, w, h)
                            view.systemGestureExclusionRects = listOf(rect)
                        }
                    } else {
                        view.systemGestureExclusionRects = emptyList()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to set system gesture exclusion", e)
                }
            }
        }
    }

    private fun updateSideDeckHandleBackground() {
        val container = sideDeckHandleContainer ?: return
        val innerView = container.getChildAt(0) ?: return
        val isRight = sideDeckConfig.edge.uppercase() != "LEFT"
        val density = resources.displayMetrics.density
        val widthPx = (sideDeckConfig.handleWidthDp * density).toInt().coerceIn(5, 80)

        val innerParams = (innerView.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(widthPx, FrameLayout.LayoutParams.MATCH_PARENT)
        innerParams.width = widthPx
        innerParams.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        innerView.layoutParams = innerParams

        val baseColor = try {
            Color.parseColor(sideDeckConfig.handleColorHex)
        } catch (_: Exception) {
            Color.parseColor("#4F46E5")
        }
        val alphaInt = (sideDeckConfig.handleOpacity * 255).toInt().coerceIn(30, 255)
        val colorWithAlpha = Color.argb(alphaInt, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))

        val radius = sideDeckConfig.handleRoundnessDp * density
        val radii = if (sideDeckConfig.handleEdgeDistanceDp > 0) {
            floatArrayOf(radius, radius, radius, radius, radius, radius, radius, radius)
        } else if (isRight) {
            floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius)
        } else {
            floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f)
        }

        fun tint(a: Int, c: Int = baseColor) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
        // Frosted glass: see-through tint, bright top, thin light rim and a gloss streak
        val body = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(tint(alphaInt * 45 / 100 + 50, Color.WHITE), tint(alphaInt * 45 / 100), tint(alphaInt * 65 / 100))
        ).apply {
            cornerRadii = radii
            setStroke(density.toInt().coerceAtLeast(1), Color.argb(150, 255, 255, 255))
        }
        val gloss = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(170, 255, 255, 255), Color.argb(20, 255, 255, 255))
        ).apply { cornerRadius = widthPx.toFloat() }
        val drawable = android.graphics.drawable.LayerDrawable(arrayOf(body, gloss)).apply {
            val inset = (2 * density).toInt()
            setLayerInset(1, inset, inset * 3, (widthPx - inset - widthPx / 4).coerceAtLeast(0), inset * 3)
        }
        innerView.background = drawable
    }

    private fun setupSideDeckHandleTouch(view: View) {
        var downX = 0f
        var downY = 0f
        var hasMoved = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    hasMoved = false
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    val isRight = sideDeckConfig.edge.uppercase() != "LEFT"
                    // Swiping inward opens panel
                    if (!hasMoved) {
                        val isSwipingInward = if (isRight) (dx < -15f && Math.abs(dx) > Math.abs(dy) * 0.7f) else (dx > 15f && Math.abs(dx) > Math.abs(dy) * 0.7f)
                        if (isSwipingInward) {
                            hasMoved = true
                            if (sideDeckConfig.vibrateOnTouch) vibrateFeedback()
                            openSideDeckPanel()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    true
                }
                else -> false
            }
        }
    }

    fun openSideDeckPanel(forceViewer: Boolean = false, startTab: Int = SideDeckViewer.TAB_IMAGES) {
        if (sideDeckPanelContainer != null) return
        if (isDeviceLocked()) return

        val density = resources.displayMetrics.density
        val isRight = sideDeckConfig.edge.uppercase() != "LEFT"
        // Media Viewer mode turns the deck into big photo / video / document tiles.
        val mediaMode = forceViewer || SideDeckPrefs.isMediaViewer(this)
        val showAppNames = SideDeckPrefs.showAppNames(this)
        val columns = SideDeckPrefs.columns(this)
        val appCols = SideDeckPrefs.appColumns(this)
        val widthScale = SideDeckPrefs.deckWidthPercent(this) / 100f
        val (screenW, screenH) = deckScreenSize()
        val deckEdgePx = (sideDeckConfig.deckEdgeDistanceDp * density).toInt()
        val maxDeckW = screenW - deckEdgePx - (16 * density).toInt()
        fun viewerWidth(cols: Int): Int =
            minOf(((if (cols == 1) 184 else 308) * widthScale * density).toInt(), maxDeckW)
        // 1 column: the classic slim deck. 2 columns: room for two app icons side by side.
        val baseAppsDp = if (appCols == 1) (if (showAppNames) 84 else 64) else (if (showAppNames) 148 else 116)
        val minAppsDp = 20 + appCols * 44
        val dockWidth = if (mediaMode) viewerWidth(columns)
        else minOf(((baseAppsDp * widthScale).coerceAtLeast(minAppsDp.toFloat()) * density).toInt(), maxDeckW)
        // The deck always has the same height (set in the deck settings); the content inside scrolls.
        val deckHeight = (screenH * SideDeckPrefs.deckHeightPercent(this) / 100f).toInt()

        val root = FrameLayout(this)
        val windowParams = WindowManager.LayoutParams().apply {
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.MATCH_PARENT
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            format = PixelFormat.TRANSLUCENT
            gravity = Gravity.CENTER
        }

        // Invisible backdrop: the screen is no longer dimmed, but tapping outside the deck still closes it
        val backdrop = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                closeSideDeckPanel()
            }
        }
        root.addView(backdrop, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Floating Capsule Dock Container
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val dockBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = sideDeckConfig.deckRoundnessDp * density
                setColor(Color.parseColor("#E012121D"))
            }
            background = dockBg
            elevation = 20f * density
            // Vertical padding of the apps deck lives inside the scrolling list, so icons that scroll out of the
            // deck are cut by the rounded corners (same radius as the deck) instead of by a straight line.
            val vPad = if (mediaMode) (14 * density).toInt() else 0
            setPadding((10 * density).toInt(), vPad, (10 * density).toInt(), vPad)
            val deckRadiusPx = sideDeckConfig.deckRoundnessDp * density
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val r = minOf(deckRadiusPx, minOf(view.width, view.height) / 2f)
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            // Rounded clipping of the whole deck is only needed for the apps deck (icons scroll under the corners).
            // The media viewer already has padding and rounded tiles, and clipping a big scrolling grid on every
            // frame made it feel heavy.
            clipToOutline = !mediaMode
        }

        val dockParams = FrameLayout.LayoutParams(dockWidth, deckHeight).apply {
            gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
            val edgeMargin = (sideDeckConfig.deckEdgeDistanceDp * density).toInt()
            if (isRight) {
                marginEnd = edgeMargin
            } else {
                marginStart = edgeMargin
            }
        }
        root.addView(dock, dockParams)

        val animatedViews = mutableListOf<View>()

        // Content of the deck (tools, apps and the "+" button) lives in ONE scrolling list, so the deck keeps
        // the same height however many apps or controls are added.
        val scrollContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (14 * density).toInt(), 0, (14 * density).toInt())
        }
        // Layout helpers for the 1 / 2 column apps deck
        val cellWidthPx = ((dockWidth - (20 * density).toInt()) / appCols).coerceAtLeast(1)
        var toolsGrid: GridLayout? = null
        var appsGrid: GridLayout? = null
        fun addToGrid(grid: GridLayout, v: View) {
            val holder = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                addView(v)
            }
            grid.addView(holder, GridLayout.LayoutParams().apply { width = cellWidthPx })
        }
        fun addDeckTool(v: View) {
            if (appCols == 1) { scrollContent.addView(v); return }
            val g = toolsGrid ?: GridLayout(this).apply { columnCount = appCols }.also {
                toolsGrid = it
                scrollContent.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            addToGrid(g, v)
        }
        fun addDeckApp(v: View) {
            if (appCols == 1) { scrollContent.addView(v); return }
            val g = appsGrid ?: GridLayout(this).apply { columnCount = appCols }.also {
                appsGrid = it
                scrollContent.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            addToGrid(g, v)
        }
        if (!mediaMode) {
            val deckScroll = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(scrollContent, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            dock.addView(deckScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        // 2a. Media Viewer: photos, videos and files (created first so the Recent Files control can reach it)
        if (mediaMode) {
            val sidePad = (20 * density).toInt()

            // System controls in one scrollable strip above the viewer
            val visibleToolIds = if (sideDeckConfig.showSystemTools) SideDeckPrefs.visibleTools(this) else emptyList()
            if (visibleToolIds.isNotEmpty()) {
                val strip = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                visibleToolIds.forEach { id ->
                    createDeckTool(id, 36, true)?.let { tv ->
                        (tv.layoutParams as? LinearLayout.LayoutParams)?.apply {
                            bottomMargin = 0
                            marginEnd = (8 * density).toInt()
                        }
                        strip.addView(tv)
                        animatedViews.add(tv)
                    }
                }
                dock.addView(
                    HorizontalScrollView(this).apply {
                        isHorizontalScrollBarEnabled = false
                        overScrollMode = View.OVER_SCROLL_NEVER
                        addView(strip)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = (8 * density).toInt()
                    }
                )
            }

            val viewer = SideDeckViewer(
                context = this,
                handler = handler,
                innerWidthPx = dockWidth - sidePad,
                columns = columns,
                startTab = startTab,
                onOpen = { item -> openMediaEntry(item) },
                onNeedPermission = {
                    closeSideDeckPanel()
                    packageManager.getLaunchIntentForPackage(packageName)?.let {
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(it)
                    }
                },
                onAddFolder = { launchFolderPicker() },
                onDragBegan = { items -> onSideDeckMediaDragBegan(root, items) },
                onColumnsToggle = { cols ->
                    SideDeckPrefs.setColumns(this, cols)
                    val w = viewerWidth(cols)
                    dock.layoutParams = (dock.layoutParams as FrameLayout.LayoutParams).apply { width = w }
                    dock.requestLayout()
                    sideDeckViewer?.applyLayout(w - sidePad, cols)
                }
            )
            sideDeckViewer = viewer
            dock.addView(viewer.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            // first tap on the backdrop clears a selection, the next one closes the deck
            backdrop.setOnClickListener {
                if (viewer.hasSelection()) viewer.clearSelection() else closeSideDeckPanel()
            }
        } else if (sideDeckConfig.showSystemTools) {
            // 1. Quick action tools (round buttons). Which ones show, and in which order, is set in the "+" edit menu.
            val visibleToolIds = SideDeckPrefs.visibleTools(this)
            visibleToolIds.forEach { id ->
                createDeckTool(id, 42, false)?.let { tv ->
                    addDeckTool(tv)
                    animatedViews.add(tv)
                }
            }
            if (visibleToolIds.isNotEmpty()) {
                // Subtle horizontal accent divider separating tools and apps
                val divider = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams((20 * density).toInt(), (1.5f * density).toInt().coerceAtLeast(1)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = (4 * density).toInt()
                        bottomMargin = (10 * density).toInt()
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 1f * density
                        setColor(Color.parseColor("#30FFFFFF"))
                    }
                }
                scrollContent.addView(divider)
                animatedViews.add(divider)
            }
        }

        // 2. Bottom Group (Pinned Apps), scrollable so any number of apps can be reached
        if (!mediaMode && sideDeckConfig.showShortcutApps) {
            val userPinned = sideDeckConfig.pinnedAppPackages
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            val targetPackages = if (userPinned.isNotEmpty()) {
                userPinned
            } else {
                val intent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
                val resolveList = packageManager.queryIntentActivities(intent, 0)
                resolveList.map { it.activityInfo.packageName }
                    .filter { it != packageName }
                    .distinct()
                    .take(4)
            }

            targetPackages.forEach { pkg ->
                val appIconView = ImageView(this).apply {
                    val iconSize = (40 * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        bottomMargin = (8 * density).toInt()
                    }
                    val appIcon = try { packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
                    if (appIcon != null) {
                        setImageDrawable(appIcon)
                    } else {
                        setImageResource(android.R.drawable.sym_def_app_icon)
                    }

                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, 10f * density)
                        }
                    }
                    clipToOutline = true
                    isClickable = true
                    isFocusable = true

                    val outValue = android.util.TypedValue()
                    context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
                    setBackgroundResource(outValue.resourceId)

                    setOnTouchListener(object : View.OnTouchListener {
                        private var initialX = 0f
                        private var initialY = 0f
                        private var longPressed = false
                        private var movedFar = false
                        private var armedHaptic = false
                        private var ghostView: FrameLayout? = null
                        private var pressedView: View? = null
                        private val density = resources.displayMetrics.density
                        private val thresholdPx = 65 * density
                        private val touchSlopPx = 10 * density
                        private val ghostSize = (64 * density).toInt()
                        private val iconLocation = IntArray(2)
                        private val svc = this@NotchAccessibilityService

                        // A plain drag does nothing (the list just scrolls). Only HOLD first, then drag.
                        private val longPressRunnable = Runnable {
                            val v = pressedView ?: return@Runnable
                            longPressed = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            vibrateLight()
                            createGhostView(pkg, initialX, initialY)
                            v.visibility = View.INVISIBLE
                        }

                        override fun onTouch(v: View, event: MotionEvent): Boolean {
                            when (event.action) {
                                MotionEvent.ACTION_DOWN -> {
                                    pressedView = v
                                    initialX = event.rawX
                                    initialY = event.rawY
                                    longPressed = false
                                    movedFar = false
                                    armedHaptic = false
                                    v.getLocationOnScreen(iconLocation)
                                    svc.handler.postDelayed(longPressRunnable, 350L)
                                    return true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    val dx = event.rawX - initialX
                                    val dy = event.rawY - initialY
                                    if (!longPressed) {
                                        if (Math.abs(dx) > touchSlopPx || Math.abs(dy) > touchSlopPx) {
                                            movedFar = true
                                            svc.handler.removeCallbacks(longPressRunnable)
                                        }
                                        return true
                                    }
                                    updateGhostPosition(event.rawX, event.rawY)
                                    val distance = if (isRight) -dx else dx
                                    val ghost = ghostView
                                    if (distance > thresholdPx) {
                                        if (!armedHaptic) {
                                            armedHaptic = true
                                            vibrateLight()
                                            ghost?.animate()?.scaleX(1.15f)?.scaleY(1.15f)?.setDuration(100)?.start()
                                        }
                                    } else if (armedHaptic) {
                                        armedHaptic = false
                                        ghost?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(100)?.start()
                                    }
                                    return true
                                }
                                MotionEvent.ACTION_UP -> {
                                    svc.handler.removeCallbacks(longPressRunnable)
                                    v.parent?.requestDisallowInterceptTouchEvent(false)
                                    val dx = event.rawX - initialX
                                    val distance = if (isRight) -dx else dx
                                    if (longPressed) {
                                        if (distance > thresholdPx) triggerSplitView(pkg, v) else animateGhostBack(v)
                                    } else if (!movedFar) {
                                        v.visibility = View.VISIBLE
                                        vibrateFeedback()
                                        closeSideDeckPanel()
                                        launchAppInFloatingWindow(pkg)
                                    }
                                    return true
                                }
                                MotionEvent.ACTION_CANCEL -> {
                                    svc.handler.removeCallbacks(longPressRunnable)
                                    if (longPressed) animateGhostBack(v) else v.visibility = View.VISIBLE
                                    return true
                                }
                            }
                            return false
                        }

                        private fun createGhostView(pkg: String, x: Float, y: Float) {
                            val appIcon = try { packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
                            // dynamic colour taken from the app icon itself
                            val bgColor = SideDeckColors.dominantColor(appIcon)
                            val iconPx = (40 * density).toInt()
                            val ghost = FrameLayout(svc).apply {
                                val bgView = View(svc).apply {
                                    background = GradientDrawable().apply {
                                        shape = GradientDrawable.RECTANGLE
                                        cornerRadius = 20f * density
                                        setColor(bgColor)
                                        setStroke((1.5f * density).toInt().coerceAtLeast(1), Color.argb(110, 255, 255, 255))
                                    }
                                    alpha = 0.95f
                                }
                                addView(bgView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                                val iconView = ImageView(svc).apply {
                                    if (appIcon != null) setImageDrawable(appIcon) else setImageResource(android.R.drawable.sym_def_app_icon)
                                    outlineProvider = object : ViewOutlineProvider() {
                                        override fun getOutline(view: View, outline: Outline) {
                                            outline.setRoundRect(0, 0, view.width, view.height, 10f * density)
                                        }
                                    }
                                    clipToOutline = true
                                }
                                addView(iconView, FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER))
                                scaleX = 0.6f
                                scaleY = 0.6f
                                alpha = 0f
                            }

                            val params = WindowManager.LayoutParams().apply {
                                width = ghostSize
                                height = ghostSize
                                type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                format = PixelFormat.TRANSLUCENT
                                gravity = Gravity.TOP or Gravity.START
                                this.x = (x - ghostSize / 2).toInt()
                                this.y = (y - ghostSize / 2).toInt()
                            }

                            try {
                                windowManager.addView(ghost, params)
                                ghostView = ghost
                                ghost.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(130)
                                    .setInterpolator(OvershootInterpolator(1.4f)).start()
                            } catch (e: Exception) {
                                Log.e(TAG, "Failed to add ghost view", e)
                            }
                        }

                        private fun updateGhostPosition(x: Float, y: Float) {
                            val ghost = ghostView ?: return
                            val params = ghost.layoutParams as? WindowManager.LayoutParams ?: return
                            params.x = (x - ghostSize / 2).toInt()
                            params.y = (y - ghostSize / 2).toInt()
                            try {
                                windowManager.updateViewLayout(ghost, params)
                            } catch (_: Exception) {}
                        }

                        private fun animateGhostBack(originalView: View) {
                            val ghost = ghostView
                            if (ghost == null) {
                                originalView.visibility = View.VISIBLE
                                return
                            }
                            val params = ghost.layoutParams as WindowManager.LayoutParams
                            val startX = params.x.toFloat()
                            val startY = params.y.toFloat()
                            val targetX = iconLocation[0].toFloat() - (ghostSize - originalView.width) / 2f
                            val targetY = iconLocation[1].toFloat() - (ghostSize - originalView.height) / 2f

                            ValueAnimator.ofFloat(0f, 1f).apply {
                                duration = 250L
                                interpolator = OvershootInterpolator(1.2f)
                                addUpdateListener { valueAnimator ->
                                    val fraction = valueAnimator.animatedValue as Float
                                    params.x = (startX + (targetX - startX) * fraction).toInt()
                                    params.y = (startY + (targetY - startY) * fraction).toInt()
                                    try {
                                        windowManager.updateViewLayout(ghost, params)
                                    } catch (_: Exception) {}
                                }
                                addListener(object : android.animation.AnimatorListenerAdapter() {
                                    override fun onAnimationEnd(animation: android.animation.Animator) {
                                        removeGhost()
                                        originalView.visibility = View.VISIBLE
                                    }
                                })
                            }.start()
                        }

                        private fun removeGhost() {
                            ghostView?.let {
                                try {
                                    windowManager.removeView(it)
                                } catch (_: Exception) {}
                            }
                            ghostView = null
                        }

                        private fun triggerSplitView(pkg: String, originalView: View) {
                            val ghost = ghostView
                            if (ghost != null) {
                                ghost.animate()
                                    .scaleX(0.2f)
                                    .scaleY(0.2f)
                                    .alpha(0f)
                                    .setDuration(180)
                                    .withEndAction {
                                        removeGhost()
                                        originalView.visibility = View.VISIBLE
                                    }
                                    .start()
                            } else {
                                originalView.visibility = View.VISIBLE
                            }

                            performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                            closeSideDeckPanel()

                            svc.handler.postDelayed({
                                launchAppInSplitView(pkg)
                            }, 300)
                        }
                    })
                }
                if (showAppNames) {
                    val appLabel = try {
                        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
                    } catch (_: Exception) {
                        pkg.substringAfterLast('.')
                    }
                    (appIconView.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = (2 * density).toInt()
                    val cell = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        addView(appIconView)
                        addView(TextView(this@NotchAccessibilityService).apply {
                            text = appLabel
                            textSize = 9.5f
                            setTextColor(Color.parseColor("#E6FFFFFF"))
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setPadding(0, 0, 0, (8 * density).toInt())
                            setOnClickListener {
                                vibrateFeedback()
                                closeSideDeckPanel()
                                launchAppInFloatingWindow(pkg)
                            }
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    }
                    cell.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    addDeckApp(cell)
                    animatedViews.add(cell)
                } else {
                    addDeckApp(appIconView)
                    animatedViews.add(appIconView)
                }
            }

        }

        // 3. Bottom Edit Action ('+'): opens the edit menu (add apps / re-arrange). It never opens the app.
        if (!mediaMode) {
            val editBtn = TextView(this).apply {
                text = "+"
                setTextColor(Color.WHITE)
                textSize = 18f
                gravity = Gravity.CENTER
                val btnSize = (34 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = (6 * density).toInt()
                    bottomMargin = (4 * density).toInt()
                }
                val bg = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#232338"))
                }
                background = bg
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    vibrateFeedback()
                    showSideDeckEditMenu(root)
                }
            }
            scrollContent.addView(editBtn)
            animatedViews.add(editBtn)
        }

        sideDeckPanelContainer = root
        try {
            windowManager.addView(root, windowParams)

            // Handle expanding morph animation
            sideDeckHandleContainer?.getChildAt(0)?.let { handleInner ->
                handleInner.animate()
                    .scaleX(3f)
                    .scaleY(4f)
                    .alpha(0f)
                    .setDuration(220)
                    .withEndAction {
                        // only if the deck is still open (it may have been closed or rotated away meanwhile)
                        if (sideDeckPanelContainer != null) sideDeckHandleContainer?.visibility = View.INVISIBLE
                    }
                    .start()
            }

            // Morph/expand dock from the trigger location
            dock.scaleX = 0.2f
            dock.scaleY = 0.3f
            dock.translationX = if (isRight) (20f * density) else (-20f * density)
            dock.alpha = 0f

            dock.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationX(0f)
                .alpha(1f)
                .setDuration(220)
                .setInterpolator(OvershootInterpolator(1.15f))
                .start()

            backdrop.animate()
                .alpha(1f)
                .setDuration(220)
                .start()

            // Staggered icon pop-in animation
            animatedViews.forEachIndexed { index, view ->
                view.alpha = 0f
                view.scaleX = 0.5f
                view.scaleY = 0.5f
                view.translationY = 10f * density
                view.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setDuration(190)
                    .setStartDelay(index * 22L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error showing side deck panel", e)
            sideDeckPanelContainer = null
        }
    }

    fun closeSideDeckPanel() {
        val root = sideDeckPanelContainer ?: return
        val dock = root.getChildAt(1) ?: return
        val backdrop = root.getChildAt(0) ?: return
        val isRight = sideDeckConfig.edge.uppercase() != "LEFT"
        val density = resources.displayMetrics.density

        // Restore trigger handle visibility and shrink back
        sideDeckHandleContainer?.visibility = View.VISIBLE
        sideDeckHandleContainer?.getChildAt(0)?.let { handleInner ->
            handleInner.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(170)
                .start()
        }

        // Beautiful Off-screen Translation & Fade Out with AccelerateInterpolator(1.5f)
        val translationOffset = if (isRight) (100f * density) else (-100f * density)
        dock.animate()
            .translationX(translationOffset)
            .alpha(0f)
            .setDuration(220)
            .setInterpolator(AccelerateInterpolator(1.5f))
            .start()

        backdrop.animate()
            .alpha(0f)
            .setDuration(220)
            .withEndAction {
                removeSideDeckPanel()
            }
            .start()
    }

    private fun removeSideDeckPanel() {
        // A drag out of the deck is running: keep its window alive until endSideDeckMediaDrag() runs
        if (sideDeckDragInProgress) return
        sideDeckPanelContainer?.let { root ->
            try {
                windowManager.removeView(root)
            } catch (e: Exception) {
                Log.e(TAG, "Error removing side deck panel", e)
            }
        }
        sideDeckPanelContainer = null
        sideDeckEditMenuView = null
        sideDeckViewer = null
        // The open animation hides the handle. If the deck is removed without the normal close animation
        // (rotation, full screen app, lock screen) the handle used to stay hidden for good, so bring it back.
        resetDeckHandleLook()
    }

    /** Closes the deck right away, with no animation (rotation, lock screen). */
    private fun closeSideDeckPanelNow() {
        if (sideDeckPanelContainer != null) removeSideDeckPanel() else resetDeckHandleLook()
    }

    /** Puts the trigger handle back to its normal look after the open animation made it invisible. */
    private fun resetDeckHandleLook() {
        sideDeckHandleContainer?.let { container ->
            container.getChildAt(0)?.let { inner ->
                inner.animate().cancel()
                inner.scaleX = 1f
                inner.scaleY = 1f
                inner.alpha = 1f
            }
            if (!isDeviceLocked()) container.visibility = View.VISIBLE
        }
    }

    // ---- Side Deck: system controls, edit menu and media viewer helpers ----

    private var sideDeckEditMenuView: View? = null
    private var sideDeckViewer: SideDeckViewer? = null
    private val sideDeckDragSafetyClose = Runnable { endSideDeckMediaDrag() }

    private fun deckToolIcon(id: String): Int = when (id) {
        SideDeckTools.SCREENSHOT -> com.example.R.drawable.ic_camera
        SideDeckTools.QUICK_SETTINGS -> com.example.R.drawable.ic_settings
        SideDeckTools.FLASHLIGHT -> com.example.R.drawable.ic_flashlight
        SideDeckTools.LOCK -> com.example.R.drawable.ic_lock
        SideDeckTools.SCREEN_RECORD -> com.example.R.drawable.ic_screen_record
        SideDeckTools.AUDIO_RECORD -> com.example.R.drawable.ic_mic_record
        else -> com.example.R.drawable.ic_recent_files
    }

    private fun deckToolColor(id: String): Int = when (id) {
        SideDeckTools.SCREENSHOT -> com.example.util.ColorHelper.getDynamicColorSafe(this, android.R.color.system_accent1_500, "#DC2626")
        SideDeckTools.QUICK_SETTINGS -> com.example.util.ColorHelper.getDynamicColorSafe(this, android.R.color.system_accent2_500, "#2563EB")
        SideDeckTools.FLASHLIGHT ->
            if (isFlashlightOn) Color.parseColor("#D97706")
            else com.example.util.ColorHelper.getDynamicColorSafe(this, android.R.color.system_accent1_500, "#4F46E5")
        SideDeckTools.LOCK -> com.example.util.ColorHelper.getDynamicColorSafe(this, android.R.color.system_neutral1_800, "#334155")
        SideDeckTools.SCREEN_RECORD -> Color.parseColor("#E11D48")
        SideDeckTools.AUDIO_RECORD -> Color.parseColor("#0D9488")
        else -> Color.parseColor("#7C3AED")
    }

    /** One round system-control button of the deck. */
    private fun createDeckTool(id: String, sizeDp: Int, inViewer: Boolean): View? {
        val icon = deckToolIcon(id)
        return when (id) {
            SideDeckTools.SCREENSHOT -> createDockToolButton(icon, deckToolColor(id), sizeDp) {
                closeSideDeckPanel()
                handler.postDelayed({
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                    } else {
                        Toast.makeText(this, "Screenshot requires Android 9+", Toast.LENGTH_SHORT).show()
                    }
                }, 180)
            }
            SideDeckTools.QUICK_SETTINGS -> createDockToolButton(icon, deckToolColor(id), sizeDp) {
                closeSideDeckPanel()
                performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            }
            SideDeckTools.FLASHLIGHT -> createDockToolButton(icon, deckToolColor(id), sizeDp) { view ->
                toggleFlashlight()
                (view.background as? GradientDrawable)?.setColor(deckToolColor(SideDeckTools.FLASHLIGHT))
            }
            SideDeckTools.LOCK -> createDockToolButton(icon, deckToolColor(id), sizeDp) {
                closeSideDeckPanel()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                } else {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
            }
            SideDeckTools.SCREEN_RECORD -> createDockToolButton(icon, deckToolColor(id), sizeDp) {
                closeSideDeckPanel()
                handler.postDelayed({ startSystemScreenRecording() }, 300L)
            }
            SideDeckTools.AUDIO_RECORD -> createDockToolButton(icon, deckToolColor(id), sizeDp) {
                closeSideDeckPanel()
                handler.postDelayed({ startSystemAudioRecorder() }, 250L)
            }
            SideDeckTools.RECENT_FILES -> createDockToolButton(icon, deckToolColor(id), sizeDp) {
                val viewer = sideDeckViewer
                if (inViewer && viewer != null) {
                    viewer.showTab(SideDeckViewer.TAB_RECENT)
                } else {
                    // open the deck again as the viewer, on its Recent tab
                    closeSideDeckPanel()
                    handler.postDelayed({ openSideDeckPanel(true, SideDeckViewer.TAB_RECENT) }, 320L)
                }
            }
            else -> null
        }
    }

    /**
     * Starts the phone's own screen recorder: opens Quick Settings, taps the "Screen record" tile and then the
     * "Start" button of the system dialog. Needs the Screen record tile on the first page of Quick Settings.
     */
    private fun startSystemScreenRecording() {
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        val tileNames = listOf("screen record", "screen recorder", "screen recording", "screenrecord", "record screen", "screen rec")
        var attempts = 0
        fun tryTile() {
            attempts++
            val node = findNodeByText(tileNames, false)
            if (node != null && clickNodeOrParent(node)) {
                handler.postDelayed({ confirmSystemRecordDialog(0) }, 800L)
            } else if (attempts < 8) {
                handler.postDelayed({ tryTile() }, 350L)
            } else {
                toastOnMain("Screen record tile not found. Add it to the first page of Quick Settings.", true)
            }
        }
        handler.postDelayed({ tryTile() }, 700L)
    }

    private fun confirmSystemRecordDialog(attempt: Int) {
        val node = findNodeByText(listOf("start", "start now", "start recording"), true)
        if (node != null && clickNodeOrParent(node)) return
        if (attempt < 6) handler.postDelayed({ confirmSystemRecordDialog(attempt + 1) }, 350L)
    }

    private fun findNodeByText(needles: List<String>, exact: Boolean): AccessibilityNodeInfo? {
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            windows?.forEach { w -> w.root?.let { roots.add(it) } }
        } catch (_: Exception) {}
        try {
            rootInActiveWindow?.let { roots.add(it) }
        } catch (_: Exception) {}
        for (r in roots) {
            val found = searchNodeByText(r, needles, exact, 0)
            if (found != null) return found
        }
        return null
    }

    private fun searchNodeByText(node: AccessibilityNodeInfo?, needles: List<String>, exact: Boolean, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 30) return null
        val t = (node.text?.toString() ?: "").lowercase().trim()
        val d = (node.contentDescription?.toString() ?: "").lowercase().trim()
        val hit = needles.any { n -> if (exact) (t == n || d == n) else (t.contains(n) || d.contains(n)) }
        if (hit) return node
        for (i in 0 until node.childCount) {
            val r = searchNodeByText(node.getChild(i), needles, exact, depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var hops = 0
        while (n != null && hops < 6) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
            hops++
        }
        return false
    }

    /** Opens the phone's own sound recorder app. */
    private fun startSystemAudioRecorder() {
        try {
            startActivity(
                Intent(android.provider.MediaStore.Audio.Media.RECORD_SOUND_ACTION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            toastOnMain("No system sound recorder found on this phone", true)
        }
    }

    /** Opens the folder picker (an invisible helper screen) so a folder can be added to the Files view. */
    private fun launchFolderPicker() {
        removeSideDeckPanel()
        restoreSideDeckHandle()
        try {
            startActivity(
                Intent(this, SideDeckFolderPickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not open folder picker", e)
        }
    }

    private fun restoreSideDeckHandle() {
        sideDeckHandleContainer?.visibility = View.VISIBLE
        sideDeckHandleContainer?.getChildAt(0)?.animate()?.scaleX(1f)?.scaleY(1f)?.alpha(1f)?.setDuration(150)?.start()
    }

    private fun parsePinnedApps(csv: String): List<String> =
        csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    private fun showSideDeckEditMenu(root: FrameLayout) {
        if (sideDeckEditMenuView != null) return
        val specs = SideDeckTools.ALL.associateWith { id ->
            ToolRowSpec(id, SideDeckTools.label(id), deckToolIcon(id), deckToolColor(id))
        }
        val menu = SideDeckEditMenu(
            context = this,
            handler = handler,
            pinnedStart = parsePinnedApps(sideDeckConfig.pinnedAppPackages),
            excludePackage = packageName,
            toolSpecs = specs,
            toolOrderStart = SideDeckPrefs.toolOrder(this),
            hiddenStart = SideDeckPrefs.hiddenTools(this),
            foldersStart = SideDeckPrefs.folders(this),
            onChanged = { savePinnedApps(it) },
            onToolsChanged = { order, hidden ->
                SideDeckPrefs.setToolOrder(this, order)
                SideDeckPrefs.setHiddenTools(this, hidden)
            },
            onAddFolder = { launchFolderPicker() },
            onRemoveFolder = { SideDeckPrefs.removeFolder(this, it) },
            onDone = { finalList -> finishSideDeckEdit(finalList) }
        )
        val v = menu.view
        v.alpha = 0f
        root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        v.animate().alpha(1f).setDuration(150).start()
        sideDeckEditMenuView = v
    }

    private fun savePinnedApps(list: List<String>) {
        val updated = sideDeckConfig.copy(pinnedAppPackages = list.joinToString(","))
        sideDeckConfig = updated
        serviceScope.launch {
            try {
                repository.updateSideDeckConfig(updated)
            } catch (e: Exception) {
                Log.e(TAG, "Could not save pinned apps", e)
            }
        }
    }

    /** Done / tap outside: rebuild the deck so it shows the new list straight away. */
    private fun finishSideDeckEdit(finalList: List<String>) {
        savePinnedApps(finalList)
        removeSideDeckPanel()
        handler.postDelayed({ if (sideDeckPanelContainer == null && sideDeckConfig.enabled) openSideDeckPanel() }, 40L)
    }

    private fun openMediaEntry(entry: FileItem) {
        closeSideDeckPanel()
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(entry.uri, entry.mime)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            )
        } catch (e: Exception) {
            Toast.makeText(this, "No app can open this file", Toast.LENGTH_SHORT).show()
        }
    }

    // Files being dragged out of the media viewer, and the app the deck was floating over when the drag began
    private var sideDeckDragItems: List<FileItem> = emptyList()
    private var sideDeckDragTargetPackage: String? = null
    // True from the moment a drag leaves the deck until the system reports that it ended. While it is true the
    // deck's 1-pixel window is never removed: without that window nobody is told the drag ended, and the
    // "share with the app under your finger" fallback silently never ran.
    private var sideDeckDragInProgress = false
    private var sideDeckDragFinishHandled = true
    private var lastRealAppPackage: String? = null
    private var cachedHomePackage: String? = null
    private var cachedHomePackageAt = 0L

    /**
     * A drag out of the media viewer started. The panel window is shrunk to 1 pixel so the apps underneath can
     * receive the drop; when the drag ends the panel is removed.
     *
     * When the drag ends and no app accepted the drop (the app has no drag-and-drop support), the files are shared
     * with the app they were dropped on instead, see [onSideDeckDragFinished].
     */
    private fun onSideDeckMediaDragBegan(root: FrameLayout, items: List<FileItem>) {
        sideDeckDragItems = items
        sideDeckDragInProgress = true
        sideDeckDragFinishHandled = false
        // The app the deck floats over is the best first guess for where the drop will land. Read it now,
        // while the panel is still full screen.
        sideDeckDragTargetPackage = listOfNotNull(
            topAppWindowPackage(),
            currentForegroundPackage,
            lastRealAppPackage,
            try { rootInActiveWindow?.packageName?.toString() } catch (_: Exception) { null }
        ).firstOrNull { isShareTarget(it) }

        // Listen for the end of the drag first, whatever happens to the window layout below
        root.setOnDragListener { _, event ->
            if (event.action == DragEvent.ACTION_DRAG_ENDED) {
                // Read everything now: the event object is reused by the system after this callback
                val accepted = event.result
                val x = event.x
                val y = event.y
                handler.post { onSideDeckDragFinished(accepted, x, y) }
            }
            true
        }
        handler.removeCallbacks(sideDeckDragSafetyClose)
        handler.postDelayed(sideDeckDragSafetyClose, 60_000L)

        val lp = root.layoutParams as? WindowManager.LayoutParams ?: return
        lp.width = 1
        lp.height = 1
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = 0
        lp.y = 0
        try { windowManager.updateViewLayout(root, lp) } catch (_: Exception) {}
    }

    private fun endSideDeckMediaDrag() {
        handler.removeCallbacks(sideDeckDragSafetyClose)
        sideDeckDragInProgress = false
        if (sideDeckPanelContainer == null) return
        removeSideDeckPanel()
        restoreSideDeckHandle()
    }

    /** The drag is over. If no app took the drop, share the files with the app they were dropped on. */
    private fun onSideDeckDragFinished(accepted: Boolean, x: Float, y: Float) {
        if (sideDeckDragFinishHandled) return
        sideDeckDragFinishHandled = true
        val items = sideDeckDragItems
        val deckOverPackage = sideDeckDragTargetPackage
        sideDeckDragItems = emptyList()
        sideDeckDragTargetPackage = null
        Log.d(TAG, "Deck drag ended: accepted=$accepted at ($x, $y), files=${items.size}")

        if (!accepted && items.isNotEmpty()) {
            // The app under your finger has no drag-and-drop support for this screen (for example the WhatsApp
            // chat list): hand the files to it as a share, which opens its own "Send to" screen.
            // Tried in this order: the app window at the drop point, the top app window on screen, the app the
            // deck was opened over, the last normal app that was on screen. Shared BEFORE the panel is removed
            // so our window is still alive.
            val target = listOfNotNull(
                findDropTargetPackage(x, y), topAppWindowPackage(), deckOverPackage, lastRealAppPackage
            ).firstOrNull { isShareTarget(it) }
            Log.d(TAG, "Deck drag: not accepted, share target = $target")
            if (target != null) {
                shareFilesWithApp(target, items)
            } else {
                Toast.makeText(this, "Can't drop here", Toast.LENGTH_SHORT).show()
            }
        }
        endSideDeckMediaDrag()
    }

    /** The app window at this screen position, or null when it cannot be told. */
    private fun findDropTargetPackage(x: Float, y: Float): String? {
        if (x <= 0f && y <= 0f) return null // the system gave no position
        return try {
            val bounds = Rect()
            // Windows are listed from top to bottom
            (windows ?: emptyList<AccessibilityWindowInfo>()).firstNotNullOfOrNull { w ->
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@firstNotNullOfOrNull null
                w.getBoundsInScreen(bounds)
                if (!bounds.contains(x.toInt(), y.toInt())) return@firstNotNullOfOrNull null
                w.root?.packageName?.toString()
            }
        } catch (_: Exception) {
            null
        }
    }

    /** The package of the top-most normal app window on screen, or null when it cannot be told. */
    private fun topAppWindowPackage(): String? = try {
        // Windows are listed from top to bottom; our own overlays are not application windows
        (windows ?: emptyList<AccessibilityWindowInfo>()).firstNotNullOfOrNull { w ->
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@firstNotNullOfOrNull null
            w.root?.packageName?.toString()?.takeIf { isShareTarget(it) }
        }
    } catch (_: Exception) {
        null
    }

    /** The default launcher's package, cached for a while (asking the package manager on every event is slow). */
    private fun homePackage(): String? {
        val now = SystemClock.uptimeMillis()
        if (cachedHomePackageAt == 0L || now - cachedHomePackageAt > 30_000L) {
            cachedHomePackage = try {
                packageManager.resolveActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY
                )?.activityInfo?.packageName
            } catch (_: Exception) {
                null
            }
            cachedHomePackageAt = now
        }
        return cachedHomePackage
    }

    /** True for a normal app that can be a share target (not us, the launcher, the status bar or the keyboard). */
    private fun isShareTarget(pkg: String): Boolean {
        if (pkg.isEmpty() || pkg == packageName || isIgnorableOverlayPackage(pkg)) return false
        return pkg != homePackage()
    }

    /** Sends the dragged files to [pkg] the same way the system share sheet would. */
    private fun shareFilesWithApp(pkg: String, items: List<FileItem>) {
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) {
            pkg
        }
        val uris = ArrayList(items.map { it.uri })
        val mimes = items.map { it.mime.ifBlank { "*/*" } }.distinct()
        val type = when {
            mimes.size == 1 -> mimes[0]
            mimes.map { it.substringBefore('/') }.distinct().size == 1 -> mimes[0].substringBefore('/') + "/*"
            else -> "*/*"
        }
        val clip = ClipData.newUri(contentResolver, "SkY Touch files", uris[0]).also { c ->
            uris.drop(1).forEach { c.addItem(ClipData.Item(it)) }
        }
        val single = uris.size == 1
        fun build(mimeType: String, targetPkg: String?) =
            Intent(if (single) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                if (single) putExtra(Intent.EXTRA_STREAM, uris[0])
                else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                setType(mimeType)
                if (targetPkg != null) setPackage(targetPkg)
                clipData = clip
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

        // 1) straight to the app with the real file type, 2) the same with any type (some apps only list
        // "*/*"), 3) the normal Android share sheet, so the files can still be sent somewhere.
        val attempts = ArrayList<Intent>()
        attempts.add(build(type, pkg))
        if (type != "*/*") attempts.add(build("*/*", pkg))
        for (attempt in attempts) {
            try {
                startActivity(attempt)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Share to $pkg failed: ${e.message}")
            }
        }
        try {
            startActivity(
                Intent.createChooser(build(type, null), "Send to").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Toast.makeText(this, "$label can't receive this file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun removeSideDeckHandle() {
        sideDeckHandleContainer?.let { container ->
            try {
                windowManager.removeView(container)
            } catch (e: Exception) {
                Log.e(TAG, "Error removing side deck handle", e)
            }
        }
        sideDeckHandleContainer = null
    }

    private fun createDockToolButton(
        iconResId: Int,
        bgColor: Int,
        sizeDp: Int = 42,
        onClick: (View) -> Unit
    ): ImageView {
        val density = resources.displayMetrics.density
        val btnSize = (sizeDp * density).toInt()
        val padding = (sizeDp * 10 / 42f * density).toInt()

        return ImageView(this).apply {
            setImageResource(iconResId)
            setPadding(padding, padding, padding, padding)
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (8 * density).toInt()
            }
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bgColor)
            }
            background = bg
            elevation = 4f * density
            isClickable = true
            isFocusable = true
            setOnClickListener {
                vibrateFeedback()
                onClick(it)
            }
        }
    }

    private fun getCameraId(facing: Int): Int {
        val numCameras = Camera.getNumberOfCameras()
        val info = Camera.CameraInfo()
        for (i in 0 until numCameras) {
            Camera.getCameraInfo(i, info)
            if (info.facing == facing) {
                return i
            }
        }
        return -1
    }

    private fun toggleBackCameraRecord() {
        if (isRecordingBack) {
            stopBackCameraRecord()
        } else {
            startBackCameraRecord()
        }
    }

    private fun toggleFrontCameraRecord() {
        if (isRecordingFront) {
            stopFrontCameraRecord()
        } else {
            startFrontCameraRecord()
        }
    }

    private fun startBackCameraRecord() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            handler.post {
                Toast.makeText(this, "Camera permission required for Spy Cam feature", Toast.LENGTH_LONG).show()
            }
            return
        }

        try {
            val cameraId = getCameraId(Camera.CameraInfo.CAMERA_FACING_BACK)
            if (cameraId == -1) {
                handler.post { Toast.makeText(this, "No back camera found", Toast.LENGTH_SHORT).show() }
                return
            }

            stopBackCameraRecord()

            val camera = Camera.open(cameraId)
            backCamera = camera

            val parameters = camera.parameters
            val supportedSizes = parameters.supportedVideoSizes ?: parameters.supportedPreviewSizes
            val videoSize = supportedSizes?.firstOrNull { it.width <= 1280 } ?: supportedSizes?.firstOrNull()
            
            if (videoSize != null) {
                parameters.setPreviewSize(videoSize.width, videoSize.height)
            }
            camera.parameters = parameters

            val dummyTexture = SurfaceTexture(10)
            camera.setPreviewTexture(dummyTexture)
            camera.startPreview()
            camera.unlock()

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                MediaRecorder()
            }
            backCameraRecorder = recorder

            recorder.setCamera(camera)
            recorder.setVideoSource(MediaRecorder.VideoSource.CAMERA)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)

            if (videoSize != null) {
                recorder.setVideoSize(videoSize.width, videoSize.height)
            } else {
                recorder.setVideoSize(640, 480)
            }
            recorder.setVideoFrameRate(30)
            recorder.setVideoEncodingBitRate(1500000)

            val dcimDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
            var spyCamDir = File(dcimDir, "spy cam")
            if (!spyCamDir.exists()) {
                spyCamDir.mkdirs()
            }
            if (!spyCamDir.exists() || !spyCamDir.canWrite()) {
                spyCamDir = File(getExternalFilesDir(null), "spy cam")
                if (!spyCamDir.exists()) {
                    spyCamDir.mkdirs()
                }
            }

            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val outputFile = File(spyCamDir, "SpyCam_BACK_$timeStamp.mp4")

            recorder.setOutputFile(outputFile.absolutePath)
            
            // Set max file size based on available storage to prevent corruption (leave 50MB buffer)
            try {
                val stat = StatFs(spyCamDir.absolutePath)
                val availableBytes = stat.availableBlocksLong * stat.blockSizeLong
                if (availableBytes > 50 * 1024 * 1024) {
                    recorder.setMaxFileSize(availableBytes - (50 * 1024 * 1024))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to set max file size", e)
            }
            
            recorder.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    Log.i(TAG, "Max file size reached, stopping back recording")
                    handler.post {
                        Toast.makeText(this, "Storage full. Saving recording...", Toast.LENGTH_SHORT).show()
                    }
                    stopBackCameraRecord()
                }
            }
            recorder.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaRecorder error: $what, $extra")
                stopBackCameraRecord()
            }

            recorder.prepare()
            recorder.start()

            isRecordingBack = true
            handler.post {
                Toast.makeText(this, "Silent Back Recording Started", Toast.LENGTH_SHORT).show()
            }
            updateStopRecordingTile(this)

        } catch (e: Exception) {
            Log.e(TAG, "Error starting back camera record", e)
            handler.post {
                Toast.makeText(this, "Failed to start spy camera: ${e.message}", Toast.LENGTH_SHORT).show()
            }
            cleanupBackCamera()
        }
    }

    private fun stopBackCameraRecord() {
        if (!isRecordingBack) return
        try {
            backCameraRecorder?.apply {
                try {
                    stop()
                } catch (_: Exception) {}
                reset()
                release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping back camera recorder", e)
        } finally {
            backCameraRecorder = null
        }

        try {
            backCamera?.apply {
                stopPreview()
                release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing back camera", e)
        } finally {
            backCamera = null
        }
        isRecordingBack = false
        updateStopRecordingTile(this)
        handler.post {
            Toast.makeText(this, "Silent Back Recording Saved in spy cam", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cleanupBackCamera() {
        try {
            backCameraRecorder?.release()
        } catch (_: Exception) {}
        backCameraRecorder = null

        try {
            backCamera?.release()
        } catch (_: Exception) {}
        backCamera = null
        isRecordingBack = false
        updateStopRecordingTile(this)
    }

    private fun startFrontCameraRecord() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            handler.post {
                Toast.makeText(this, "Camera permission required for Spy Cam feature", Toast.LENGTH_LONG).show()
            }
            return
        }

        try {
            val cameraId = getCameraId(Camera.CameraInfo.CAMERA_FACING_FRONT)
            if (cameraId == -1) {
                handler.post { Toast.makeText(this, "No front camera found", Toast.LENGTH_SHORT).show() }
                return
            }

            stopFrontCameraRecord()

            val camera = Camera.open(cameraId)
            frontCamera = camera

            val parameters = camera.parameters
            val supportedSizes = parameters.supportedVideoSizes ?: parameters.supportedPreviewSizes
            val videoSize = supportedSizes?.firstOrNull { it.width <= 1280 } ?: supportedSizes?.firstOrNull()
            
            if (videoSize != null) {
                parameters.setPreviewSize(videoSize.width, videoSize.height)
            }
            camera.parameters = parameters

            val dummyTexture = SurfaceTexture(10)
            camera.setPreviewTexture(dummyTexture)
            camera.startPreview()
            camera.unlock()

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                MediaRecorder()
            }
            frontCameraRecorder = recorder

            recorder.setCamera(camera)
            recorder.setVideoSource(MediaRecorder.VideoSource.CAMERA)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)

            if (videoSize != null) {
                recorder.setVideoSize(videoSize.width, videoSize.height)
            } else {
                recorder.setVideoSize(640, 480)
            }
            recorder.setVideoFrameRate(30)
            recorder.setVideoEncodingBitRate(1500000)

            val dcimDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
            var spyCamDir = File(dcimDir, "spy cam")
            if (!spyCamDir.exists()) {
                spyCamDir.mkdirs()
            }
            if (!spyCamDir.exists() || !spyCamDir.canWrite()) {
                spyCamDir = File(getExternalFilesDir(null), "spy cam")
                if (!spyCamDir.exists()) {
                    spyCamDir.mkdirs()
                }
            }

            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val outputFile = File(spyCamDir, "SpyCam_FRONT_$timeStamp.mp4")

            recorder.setOutputFile(outputFile.absolutePath)
            
            // Set max file size based on available storage to prevent corruption (leave 50MB buffer)
            try {
                val stat = StatFs(spyCamDir.absolutePath)
                val availableBytes = stat.availableBlocksLong * stat.blockSizeLong
                if (availableBytes > 50 * 1024 * 1024) {
                    recorder.setMaxFileSize(availableBytes - (50 * 1024 * 1024))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to set max file size", e)
            }
            
            recorder.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    Log.i(TAG, "Max file size reached, stopping front recording")
                    handler.post {
                        Toast.makeText(this, "Storage full. Saving recording...", Toast.LENGTH_SHORT).show()
                    }
                    stopFrontCameraRecord()
                }
            }
            recorder.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaRecorder error: $what, $extra")
                stopFrontCameraRecord()
            }

            recorder.prepare()
            recorder.start()

            isRecordingFront = true
            handler.post {
                Toast.makeText(this, "Silent Front Recording Started", Toast.LENGTH_SHORT).show()
            }
            updateStopRecordingTile(this)

        } catch (e: Exception) {
            Log.e(TAG, "Error starting front camera record", e)
            handler.post {
                Toast.makeText(this, "Failed to start spy camera: ${e.message}", Toast.LENGTH_SHORT).show()
            }
            cleanupFrontCamera()
        }
    }

    private fun stopFrontCameraRecord() {
        if (!isRecordingFront) return
        try {
            frontCameraRecorder?.apply {
                try {
                    stop()
                } catch (_: Exception) {}
                reset()
                release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping front camera recorder", e)
        } finally {
            frontCameraRecorder = null
        }

        try {
            frontCamera?.apply {
                stopPreview()
                release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing front camera", e)
        } finally {
            frontCamera = null
        }
        isRecordingFront = false
        updateStopRecordingTile(this)
        handler.post {
            Toast.makeText(this, "Silent Front Recording Saved in spy cam", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cleanupFrontCamera() {
        try {
            frontCameraRecorder?.release()
        } catch (_: Exception) {}
        frontCameraRecorder = null

        try {
            frontCamera?.release()
        } catch (_: Exception) {}
        frontCamera = null
        isRecordingFront = false
        updateStopRecordingTile(this)
    }

    @Volatile
    private var isOverlayHidden = false

    // Cellular or internet (VoIP) call. Needs no permission.
    private fun inPhoneCall(): Boolean {
        val mode = (getSystemService(Context.AUDIO_SERVICE) as AudioManager).mode
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
    }

    private var callModeListener: Any? = null

    private fun watchCalls(on: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        (callModeListener as? AudioManager.OnModeChangedListener)?.let { am.removeOnModeChangedListener(it) }
        callModeListener = null
        if (!on) return
        val listener = AudioManager.OnModeChangedListener { updateOverlayVisibility() }
        am.addOnModeChangedListener(mainExecutor, listener)
        callModeListener = listener
    }
    private var cachedExcludedSet: Set<String>? = null
    private var lastExcludedPrefsCheckTime = 0L

    fun isForegroundAppExcluded(): Boolean {
        val pkg = currentForegroundPackage ?: return false
        if (pkg == packageName) return false // Never exclude our own app so we can configure it
        val now = SystemClock.uptimeMillis()
        if (cachedExcludedSet == null || now - lastExcludedPrefsCheckTime > 4000L) {
            val prefs = getSharedPreferences("excluded_apps_prefs", Context.MODE_PRIVATE)
            cachedExcludedSet = prefs.getStringSet("excluded_packages", emptySet()) ?: emptySet()
            lastExcludedPrefsCheckTime = now
        }
        return cachedExcludedSet?.contains(pkg) == true
    }

    private fun isCurrentWindowFullScreen(): Boolean {
        if (!notchConfig.disableInFullScreen) return false
        val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (!isLandscape) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                val wins = windows
                if (wins.isNullOrEmpty()) return false
                val displayMetrics = resources.displayMetrics
                val screenWidth = displayMetrics.widthPixels
                val screenHeight = displayMetrics.heightPixels
                
                // Find focused application window or the first application window
                val appWindow = wins.find { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
                    ?: wins.find { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                
                if (appWindow != null) {
                    val bounds = Rect()
                    appWindow.getBoundsInScreen(bounds)
                    // If application window is covering at least 98% of the screen width and height, it's fullscreen
                    if (bounds.width() >= screenWidth * 0.98 && bounds.height() >= screenHeight * 0.98) {
                        return true
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error checking fullscreen window bounds", e)
            }
        }
        return false
    }

    private val overlayVisibilityRunnable = Runnable {
        applyOverlayVisibility()
    }

    private fun updateOverlayVisibility() {
        handler.removeCallbacks(overlayVisibilityRunnable)
        handler.postDelayed(overlayVisibilityRunnable, 60L)
    }

    private fun applyOverlayVisibility() {
        val isExcluded = isForegroundAppExcluded() || isCurrentWindowFullScreen() || !notchMasterEnabled || notchSuspended() || inPhoneCall()
        isOverlayHidden = isExcluded
        handler.post {
            try {
                // Update every notch gesture area's overlay window
                val notchDensity = resources.displayMetrics.density
                for (area in notchAreas) {
                    val overlay = area.container ?: continue
                    val params = overlay.layoutParams as? WindowManager.LayoutParams ?: continue

                    if (isExcluded) {
                        if (params.width != 0 || params.height != 0) {
                            params.width = 0
                            params.height = 0
                            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            overlay.visibility = View.GONE
                            windowManager.updateViewLayout(overlay, params)
                            Log.d(TAG, "Notch area ${area.geometry.id} hidden (excluded/fullscreen)")
                        }
                    } else {
                        val targetWidth = areaWidthPx(area.geometry, notchDensity)
                        val targetHeight = areaHeightPx(area.geometry, notchDensity)
                        val targetFlags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                        overlay.visibility = View.VISIBLE
                        if (params.width != targetWidth || params.height != targetHeight || params.flags != targetFlags) {
                            params.width = targetWidth
                            params.height = targetHeight
                            params.flags = targetFlags
                            windowManager.updateViewLayout(overlay, params)
                            Log.d(TAG, "Notch area ${area.geometry.id} restored (w=$targetWidth h=$targetHeight)")
                        }
                    }
                }

                if (sideDeckHandleContainer == null && sideDeckConfig.enabled && !sideDeckSuspended() && !isDeviceLocked()) {
                    updateSideDeckHandle()
                }
                // Update Side Deck Handle Container Layout Params
                // The Side Deck has its own rules (it must not depend on the notch switches): hidden in excluded
                // apps, on the lock screen and while the deck itself is paused. "Disable in full screen" is a notch
                // setting only, so the deck stays visible in full screen / landscape.
                val deckExcluded = isForegroundAppExcluded() || sideDeckSuspended() || isDeviceLocked()
                val sideDeckHandle = sideDeckHandleContainer
                if (sideDeckHandle != null) {
                    val sParams = sideDeckHandle.layoutParams as? WindowManager.LayoutParams
                    if (sParams != null) {
                        val density = resources.displayMetrics.density
                        val widthPx = (sideDeckConfig.handleWidthDp * density).toInt().coerceIn(5, 80)
                        val heightPx = (sideDeckConfig.handleHeightDp * density).toInt().coerceIn(40, 400)
                        val blockBufferPx = if (sideDeckConfig.blockBackGesture) {
                            (sideDeckConfig.backGestureBlockBufferDp * density).toInt().coerceIn(0, 80)
                        } else {
                            0
                        }
                        val totalTouchWidthPx = widthPx + blockBufferPx

                        if (deckExcluded) {
                            if (sParams.width != 0 || sParams.height != 0) {
                                sParams.width = 0
                                sParams.height = 0
                                sParams.flags = sParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                sideDeckHandle.visibility = View.GONE
                                windowManager.updateViewLayout(sideDeckHandle, sParams)
                                Log.d(TAG, "Side Deck handle hidden (excluded/fullscreen/locked)")
                            }
                        } else {
                            val targetY = deckHandleY(heightPx)
                            val hiddenByUs = sideDeckHandle.visibility != View.VISIBLE && sideDeckPanelContainer == null
                            if (hiddenByUs || sParams.width != totalTouchWidthPx || sParams.height != heightPx ||
                                sParams.y != targetY || (sParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
                            ) {
                                sParams.width = totalTouchWidthPx
                                sParams.height = heightPx
                                sParams.y = targetY
                                sParams.flags = sParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                                if (sideDeckPanelContainer == null) resetDeckHandleLook()
                                windowManager.updateViewLayout(sideDeckHandle, sParams)
                                Log.d(TAG, "Side Deck handle restored")
                            }
                        }
                    }
                }

                if (deckExcluded) {
                    removeSideDeckPanel()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in updateOverlayVisibility", e)
            }
        }
    }

    private fun vibrateLight() {
        if (notchConfig.vibrationStrength == 0) return
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        if (vibrator.hasVibrator()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(10, 60))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(10)
            }
        }
    }

    private fun launchAppInFloatingWindow(packageName: String) {
        if (packageName.isEmpty()) return
        try {
            val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            
            // Add MIUI specific extras for floating/freeform window
            intent.putExtra("miui.intent.extra.APPLICATION_LAUNCH_MODE", 1)
            intent.putExtra("com.android.systemui.extra.FLOATING_WINDOW", true)

            val metrics = resources.displayMetrics
            val screenWidth = metrics.widthPixels
            val screenHeight = metrics.heightPixels
            val width = (screenWidth * 0.75).toInt()
            val height = (screenHeight * 0.60).toInt()
            val left = (screenWidth - width) / 2
            val top = (screenHeight - height) / 2
            val bounds = Rect(left, top, left + width, top + height)

            val options = android.app.ActivityOptions.makeBasic()
            try {
                options.launchBounds = bounds
            } catch (e: Exception) {
                Log.w(TAG, "Failed to set launchBounds directly", e)
            }

            try {
                val setLaunchWindowingModeMethod = options.javaClass.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                setLaunchWindowingModeMethod.invoke(options, 5) // WINDOWING_MODE_FREEFORM
            } catch (e: Exception) {
                Log.w(TAG, "Failed to set launch windowing mode via reflection", e)
            }

            startActivity(intent, options.toBundle())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch app in floating window: $packageName", e)
            launchApp(packageName)
        }
    }

    private fun launchAppInSplitView(packageName: String) {
        if (packageName.isEmpty()) return
        try {
            val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
            intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or 
                             Intent.FLAG_ACTIVITY_NEW_TASK or 
                             Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch split app: $packageName", e)
            launchApp(packageName)
        }
    }

    fun toggleAutoClick() {
        if (autoClickEngine?.isRunning?.value == true) {
            autoClickEngine?.stop()
        } else {
            autoClickEngine?.start()
        }
    }

    fun toggleAutoClickFloatingMenu() {
        serviceScope.launch {
            val current = repository.autoClickConfigFlow.firstOrNull() ?: AutoClickConfigEntity()
            val newVisibility = !current.isMenuVisible
            repository.updateAutoClickConfig(current.copy(isMenuVisible = newVisibility))
            vibrateSoft()
        }
    }

    fun vibrateSoft() {
        val vibrator = getSystemService(android.content.Context.VIBRATOR_SERVICE) as android.os.Vibrator
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            vibrator.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_TICK))
        } else {
            vibrator.vibrate(20L)
        }
    }

    fun vibrateHeavy() {
        val vibrator = getSystemService(android.content.Context.VIBRATOR_SERVICE) as android.os.Vibrator
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            vibrator.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_HEAVY_CLICK))
        } else {
            vibrator.vibrate(60L)
        }
    }

    fun showAutoClickNotification() {
        val channelId = "autoclick_channel"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = android.app.NotificationChannel(
                channelId,
                "AutoClicker",
                android.app.NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(android.app.NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
        val stopIntent = android.content.Intent(this, com.example.service.AutoClickActionReceiver::class.java).apply {
            action = "STOP_AUTOCLICK"
        }
        val stopPendingIntent = android.app.PendingIntent.getBroadcast(
            this, 0, stopIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val notification = androidx.core.app.NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("AutoClick Studio Running")
            .setContentText("Tap to stop")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_delete, "Stop", stopPendingIntent)
            .build()
        val manager = getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        manager.notify(1002, notification)
    }

    fun hideAutoClickNotification() {
        val manager = getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        manager.cancel(1002)
    }
}
