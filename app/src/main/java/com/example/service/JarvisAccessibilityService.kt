package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.example.data.AccessibilityActionExecutor
import com.example.data.SettingsRepository
import com.example.data.TrackingStateBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * Native AccessibilityService powering:
 * - Zero-bloat TYPE_ACCESSIBILITY_OVERLAY Sci-Fi HUD Cursor
 * - dispatchGesture() taps, long-presses, continuous drag & drop, scrolls, and page swipes
 * - performGlobalAction() Home, Back, Recents app switch, and Screenshot
 * - AudioManager volume adjustment with system UI
 * - App-switcher control: open Recents, step through cards, close ONE card without touching the rest
 * - "Clear background" Accessibility macro (saves active app -> Recents -> Clear all -> relaunch)
 *
 * IMPORTANT: Android cancels any gesture in progress whenever a new one is dispatched. Every gesture
 * therefore goes through [dispatch], which tracks the in-flight gesture, and drag segments are chained
 * from completion callbacks instead of being fired on a timer. Previously overlapping drag / scroll /
 * tap dispatches cancelled each other, which made many gestures (including single taps) fail.
 */
class JarvisAccessibilityService : AccessibilityService(), AccessibilityActionExecutor {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var hudCursorView: HudCursorView? = null
    private var audioManager: AudioManager? = null
    private var hapticsEnabled: Boolean = true

    // Gesture gate: only the newest dispatched gesture may update the in-flight flag
    private var gestureSeq: Int = 0
    private var gestureInFlight: Boolean = false
    private var gestureStartedAtMs: Long = 0L

    // Scroll requests that arrive while another gesture is running are merged and replayed
    private var hasPendingScroll: Boolean = false
    private var pendingScrollX: Float = 0f
    private var pendingScrollY: Float = 0f
    private var pendingScrollDx: Float = 0f
    private var pendingScrollDy: Float = 0f

    // Continuous drag session (API 26+ willContinue strokes, chained from completion callbacks)
    private var activeDragStroke: GestureDescription.StrokeDescription? = null
    private var lastDragX: Float = 0f
    private var lastDragY: Float = 0f
    private var dragTargetX: Float = 0f
    private var dragTargetY: Float = 0f
    private var isDragSessionActive: Boolean = false
    private var dragInFlight: Boolean = false
    private var dragEndRequested: Boolean = false
    private var dragFinishing: Boolean = false

    // App switcher ("Recents") session: flick up opens it, flick up again closes the centered card only
    private var recentsModeUntilMs: Long = 0L
    private var recentsSwitchJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        attachHudOverlay()
        TrackingStateBus.attachAccessibilityExecutor(this)

        val settingsRepo = SettingsRepository(applicationContext)
        serviceScope.launch {
            settingsRepo.settingsFlow.collectLatest { settings ->
                hapticsEnabled = settings.hapticsEnabled
            }
        }

        serviceScope.launch {
            TrackingStateBus.hudState.collectLatest { state ->
                hudCursorView?.renderState(state)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        cleanupOverlayAndBus()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanupOverlayAndBus()
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cleanupOverlayAndBus() {
        TrackingStateBus.detachAccessibilityExecutor(this)
        hudCursorView?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        hudCursorView = null
    }

    private fun attachHudOverlay() {
        if (hudCursorView != null) return
        val wm = windowManager ?: return
        val view = HudCursorView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        runCatching {
            wm.addView(view, params)
            hudCursorView = view
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Threading + gesture gate
    // ---------------------------------------------------------------------------------------------

    /** The hand-tracking engine calls us from the MediaPipe thread; run everything on main. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() === Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun isGestureBusy(): Boolean {
        if (!gestureInFlight) return false
        // Watchdog in case a completion callback never arrives
        if (SystemClock.uptimeMillis() - gestureStartedAtMs > GESTURE_WATCHDOG_MS) {
            gestureInFlight = false
        }
        return gestureInFlight
    }

    /**
     * Dispatches a gesture and tracks it. [onFinished] always runs (true = completed, false = cancelled
     * or rejected). Only the newest gesture may clear [gestureInFlight], so the cancel callback of a
     * gesture that was pre-empted by a newer one cannot release the gate for the newer one.
     */
    private fun dispatch(gesture: GestureDescription, onFinished: ((Boolean) -> Unit)? = null): Boolean {
        val seq = ++gestureSeq
        gestureInFlight = true
        gestureStartedAtMs = SystemClock.uptimeMillis()
        val accepted = dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    finishGesture(seq, true, onFinished)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    finishGesture(seq, false, onFinished)
                }
            },
            mainHandler,
        )
        if (!accepted) finishGesture(seq, false, onFinished)
        return accepted
    }

    private fun finishGesture(seq: Int, completed: Boolean, onFinished: ((Boolean) -> Unit)?) {
        val isLatest = seq == gestureSeq
        if (isLatest) gestureInFlight = false
        onFinished?.invoke(completed)
        if (isLatest) flushPendingScroll()
    }

    private fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        dispatch(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
                .build(),
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Pointer gestures
    // ---------------------------------------------------------------------------------------------

    override fun performTap(x: Float, y: Float) = onMain {
        if (isDragSessionActive) return@onMain
        recentsModeUntilMs = 0L
        val (cx, cy) = clampToDisplay(x, y)
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS)
        // A tap deliberately pre-empts any scroll that is still running
        hasPendingScroll = false
        dispatch(GestureDescription.Builder().addStroke(stroke).build())
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
    }

    override fun performLongPress(x: Float, y: Float) = onMain {
        if (isDragSessionActive) return@onMain
        val (cx, cy) = clampToDisplay(x, y)
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        hasPendingScroll = false
        dispatch(GestureDescription.Builder().addStroke(stroke).build())
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = true)
    }

    override fun startDrag(x: Float, y: Float) = onMain {
        val (cx, cy) = clampToDisplay(x, y)
        lastDragX = cx
        lastDragY = cy
        dragTargetX = cx
        dragTargetY = cy
        isDragSessionActive = true
        dragEndRequested = false
        dragFinishing = false
        hasPendingScroll = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            beginDragStroke(cx, cy)
        }
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = true)
    }

    override fun moveDrag(x: Float, y: Float) = onMain {
        if (!isDragSessionActive) return@onMain
        val (cx, cy) = clampToDisplay(x, y)
        dragTargetX = cx
        dragTargetY = cy
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) pumpDrag()
    }

    override fun endDrag(x: Float, y: Float) = onMain {
        if (!isDragSessionActive) return@onMain
        val (cx, cy) = clampToDisplay(x, y)
        dragTargetX = cx
        dragTargetY = cy
        dragEndRequested = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            pumpDrag()
        } else {
            // Fallback single drag stroke for API 24-25
            val path = Path().apply {
                moveTo(lastDragX, lastDragY)
                lineTo(cx, cy)
            }
            dispatch(
                GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, 260L))
                    .build(),
            )
            resetDragSession()
        }
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun beginDragStroke(cx: Float, cy: Float) {
        val path = Path().apply {
            moveTo(cx, cy)
            lineTo(cx + 0.5f, cy + 0.5f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L, true)
        activeDragStroke = stroke
        dragInFlight = true
        dispatch(GestureDescription.Builder().addStroke(stroke).build()) { completed ->
            onDragSegmentFinished(completed)
        }
    }

    /** Sends the next drag segment, but only when the previous one has finished (never overlapping). */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun pumpDrag() {
        if (!isDragSessionActive || dragInFlight) return
        val previous = activeDragStroke ?: return
        val finishing = dragEndRequested
        val distance = hypot(dragTargetX - lastDragX, dragTargetY - lastDragY)
        if (!finishing && distance < 1.5f) return

        val path = Path().apply {
            moveTo(lastDragX, lastDragY)
            if (distance >= 0.5f) lineTo(dragTargetX, dragTargetY)
        }
        val next = runCatching {
            previous.continueStroke(path, 0L, if (finishing) 40L else 50L, !finishing)
        }.getOrNull()
        if (next == null) {
            resetDragSession()
            return
        }
        lastDragX = dragTargetX
        lastDragY = dragTargetY
        activeDragStroke = if (finishing) null else next
        dragFinishing = finishing
        dragInFlight = true
        dispatch(GestureDescription.Builder().addStroke(next).build()) { completed ->
            onDragSegmentFinished(completed)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun onDragSegmentFinished(completed: Boolean) {
        dragInFlight = false
        if (!completed || dragFinishing) {
            resetDragSession()
            return
        }
        pumpDrag()
    }

    private fun resetDragSession() {
        isDragSessionActive = false
        activeDragStroke = null
        dragInFlight = false
        dragEndRequested = false
        dragFinishing = false
    }

    override fun performScroll(startX: Float, startY: Float, dx: Float, dy: Float) = onMain {
        if (isDragSessionActive) return@onMain
        if (isGestureBusy()) {
            // Merge into one pending scroll and replay when the current gesture is done
            pendingScrollX = startX
            pendingScrollY = startY
            pendingScrollDx = if (hasPendingScroll) pendingScrollDx + dx else dx
            pendingScrollDy = if (hasPendingScroll) pendingScrollDy + dy else dy
            hasPendingScroll = true
            return@onMain
        }
        dispatchScroll(startX, startY, dx, dy)
    }

    private fun dispatchScroll(startX: Float, startY: Float, dx: Float, dy: Float) {
        val (sx, sy) = clampToDisplay(startX, startY)
        val (ex, ey) = clampToDisplay(sx + dx, sy + dy)
        // Fast, short swipes are read as page swipes by pagers; slower ones scroll lists
        val durationMs = if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) 150L else 185L
        dispatchSwipe(sx, sy, ex, ey, durationMs)
    }

    private fun flushPendingScroll() {
        if (!hasPendingScroll || isDragSessionActive || gestureInFlight) return
        hasPendingScroll = false
        val dx = pendingScrollDx
        val dy = pendingScrollDy
        pendingScrollDx = 0f
        pendingScrollDy = 0f
        dispatchScroll(pendingScrollX, pendingScrollY, dx, dy)
    }

    // ---------------------------------------------------------------------------------------------
    // Global actions
    // ---------------------------------------------------------------------------------------------

    override fun performHome() = onMain {
        recentsModeUntilMs = 0L
        performGlobalAction(GLOBAL_ACTION_HOME)
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
    }

    override fun performBack() = onMain {
        recentsModeUntilMs = 0L
        performGlobalAction(GLOBAL_ACTION_BACK)
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
    }

    private fun isInRecentsMode(): Boolean = SystemClock.uptimeMillis() < recentsModeUntilMs

    private fun extendRecentsMode() {
        recentsModeUntilMs = SystemClock.uptimeMillis() + RECENTS_MODE_MS
    }

    /**
     * Palm flick up: opens the app switcher. Pressed again while the switcher is open it closes only
     * the centered app card (swipe-up on the card), so you can drop one background app and keep all
     * the others.
     */
    override fun performAppSwitcherFlick() = onMain {
        TrackingStateBus.emitCursorPulse()
        if (isInRecentsMode()) {
            val dm = resources.displayMetrics
            val x = dm.widthPixels * 0.5f
            hasPendingScroll = false
            dispatchSwipe(x, dm.heightPixels * 0.62f, x, dm.heightPixels * 0.10f, 150L)
            extendRecentsMode()
            triggerHapticPulse(heavy = true)
        } else {
            performGlobalAction(GLOBAL_ACTION_RECENTS)
            extendRecentsMode()
            triggerHapticPulse(heavy = false)
        }
    }

    /**
     * Palm flick left/right. Inside the app switcher it steps one card and keeps the switcher open
     * (so you can pick which card to close or open). Otherwise it quick-switches to another app.
     */
    override fun performSwitchRecentApp(direction: Int) = onMain {
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
        val dm = resources.displayMetrics
        val midY = dm.heightPixels * 0.5f
        val startX = if (direction >= 0) dm.widthPixels * 0.28f else dm.widthPixels * 0.72f
        val endX = if (direction >= 0) dm.widthPixels * 0.78f else dm.widthPixels * 0.22f

        if (isInRecentsMode()) {
            hasPendingScroll = false
            dispatchSwipe(startX, midY, endX, midY, 200L)
            extendRecentsMode()
            return@onMain
        }
        if (recentsSwitchJob?.isActive == true) return@onMain
        recentsSwitchJob = serviceScope.launch {
            performGlobalAction(GLOBAL_ACTION_RECENTS)
            delay(360L)
            dispatchSwipe(startX, midY, endX, midY, 190L)
            delay(320L)
            // Tap centered card to bring switched recent app to foreground
            performTap(dm.widthPixels * 0.5f, dm.heightPixels * 0.5f)
        }
    }

    override fun performScreenshot() = onMain {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            TrackingStateBus.emitCursorPulse()
            triggerHapticPulse(heavy = true)
        }
    }

    override fun adjustMediaVolume(direction: Int) {
        val am = audioManager ?: return
        val adjust = if (direction >= 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, adjust, AudioManager.FLAG_SHOW_UI)
        triggerHapticPulse(heavy = false)
    }

    override fun runClearBackgroundMacro() {
        serviceScope.launch {
            val savedPkg = rootInActiveWindow?.packageName?.toString()
                ?.takeIf { pkg ->
                    pkg.isNotBlank() &&
                        pkg != "com.android.systemui" &&
                        !pkg.contains("launcher", ignoreCase = true)
                }

            performGlobalAction(GLOBAL_ACTION_RECENTS)
            var clickedClear = false

            // Poll up to ~1.5s for OEM Recents "Clear all" / "Close all" control to appear
            for (attempt in 0 until 8) {
                delay(180L)
                val root = rootInActiveWindow ?: continue
                val clearNode = findClearAllNode(root)
                if (clearNode != null) {
                    clickedClear = clickNodeOrParent(clearNode)
                    if (clickedClear) break
                }
            }

            // If Clear All button is off-screen to the left (Pixel Launcher behavior), scroll left once and retry
            if (!clickedClear) {
                val dm = resources.displayMetrics
                dispatchSwipe(
                    dm.widthPixels * 0.18f,
                    dm.heightPixels * 0.5f,
                    dm.widthPixels * 0.88f,
                    dm.heightPixels * 0.5f,
                    160L,
                )
                delay(320L)
                rootInActiveWindow?.let { root ->
                    findClearAllNode(root)?.let { node ->
                        clickedClear = clickNodeOrParent(node)
                    }
                }
            }

            delay(460L)
            recentsModeUntilMs = 0L

            if (!savedPkg.isNullOrBlank()) {
                val relaunch = packageManager.getLaunchIntentForPackage(savedPkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                }
                if (relaunch != null) {
                    startActivity(relaunch)
                }
            }
            TrackingStateBus.emitCursorPulse()
            triggerHapticPulse(heavy = true)
            TrackingStateBus.updateRuntime {
                it.copy(
                    lastVoiceAction = if (clickedClear) {
                        "Cleared background & relaunched app"
                    } else {
                        "Opened Recents (Clear All not found)"
                    },
                )
            }
        }
    }

    private fun findClearAllNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()

        val matchesLabel = CLEAR_ALL_KEYWORDS.any { keyword ->
            text == keyword || desc == keyword || text.contains(keyword) || desc.contains(keyword)
        }
        val matchesId = viewId.contains("clear_all") ||
            viewId.contains("close_all") ||
            viewId.contains("recents_clear") ||
            viewId.contains("dismiss_all")

        if (matchesLabel || matchesId) {
            return node
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findClearAllNode(child)
            if (match != null) return match
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
            depth++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    override fun triggerHapticPulse(heavy: Boolean) {
        if (!hapticsEnabled) return
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val effectId = if (heavy) {
                    VibrationEffect.EFFECT_HEAVY_CLICK
                } else {
                    VibrationEffect.EFFECT_CLICK
                }
                vibrator.vibrate(VibrationEffect.createPredefined(effectId))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(
                        if (heavy) 28L else 14L,
                        VibrationEffect.DEFAULT_AMPLITUDE,
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(if (heavy) 25L else 12L)
            }
        }
    }

    private fun clampToDisplay(x: Float, y: Float): Pair<Float, Float> {
        val dm = resources.displayMetrics
        val maxX = (dm.widthPixels - 2).coerceAtLeast(1).toFloat()
        val maxY = (dm.heightPixels - 2).coerceAtLeast(1).toFloat()
        return x.coerceIn(1f, maxX) to y.coerceIn(1f, maxY)
    }

    companion object {
        private const val TAP_DURATION_MS = 60L
        private const val GESTURE_WATCHDOG_MS = 1500L
        private const val RECENTS_MODE_MS = 9000L

        private val CLEAR_ALL_KEYWORDS = listOf(
            "clear all",
            "close all",
            "dismiss all",
            "clear apps",
            "clear background",
        )
    }
}
