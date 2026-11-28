package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.AccessibilityActionExecutor
import com.example.data.SettingsRepository
import com.example.data.TrackingStateBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Native AccessibilityService powering:
 * - Zero-bloat TYPE_ACCESSIBILITY_OVERLAY Sci-Fi HUD Cursor
 * - dispatchGesture() taps, long-presses, continuous drag & drop, scrolls, and page swipes
 * - performGlobalAction() Home, Back, Recents app switch, and Screenshot
 * - AudioManager volume adjustment with system UI
 * - "Clear background" Accessibility macro (saves active app -> Recents -> Clear all -> relaunch)
 */
class JarvisAccessibilityService : AccessibilityService(), AccessibilityActionExecutor {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var hudCursorView: HudCursorView? = null
    private var audioManager: AudioManager? = null
    private var hapticsEnabled: Boolean = true

    // Continuous drag stroke tracking (API 26+ willContinue strokes)
    private var activeDragStroke: GestureDescription.StrokeDescription? = null
    private var lastDragX: Float = 0f
    private var lastDragY: Float = 0f
    private var isDragSessionActive: Boolean = false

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

    override fun performTap(x: Float, y: Float) {
        val (cx, cy) = clampToDisplay(x, y)
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
    }

    override fun performLongPress(x: Float, y: Float) {
        val (cx, cy) = clampToDisplay(x, y)
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = true)
    }

    override fun startDrag(x: Float, y: Float) {
        val (cx, cy) = clampToDisplay(x, y)
        lastDragX = cx
        lastDragY = cy
        isDragSessionActive = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val path = Path().apply {
                moveTo(cx, cy)
                lineTo(cx + 0.5f, cy + 0.5f)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 60L, true)
            activeDragStroke = stroke
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = true)
    }

    override fun moveDrag(x: Float, y: Float) {
        if (!isDragSessionActive) return
        val (cx, cy) = clampToDisplay(x, y)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val prev = activeDragStroke ?: return
            val path = Path().apply {
                moveTo(lastDragX, lastDragY)
                lineTo(cx, cy)
            }
            val nextStroke = runCatching {
                prev.continueStroke(path, 0L, 50L, true)
            }.getOrNull()
            if (nextStroke != null) {
                activeDragStroke = nextStroke
                dispatchGesture(GestureDescription.Builder().addStroke(nextStroke).build(), null, null)
            }
        }
        lastDragX = cx
        lastDragY = cy
    }

    override fun endDrag(x: Float, y: Float) {
        if (!isDragSessionActive) return
        val (cx, cy) = clampToDisplay(x, y)
        isDragSessionActive = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val prev = activeDragStroke
            activeDragStroke = null
            if (prev != null) {
                val path = Path().apply {
                    moveTo(lastDragX, lastDragY)
                    lineTo(cx, cy)
                }
                runCatching {
                    val finalStroke = prev.continueStroke(path, 0L, 40L, false)
                    dispatchGesture(GestureDescription.Builder().addStroke(finalStroke).build(), null, null)
                }
            }
        } else {
            // Fallback single drag stroke for API 24-25
            val path = Path().apply {
                moveTo(lastDragX, lastDragY)
                lineTo(cx, cy)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
    }

    override fun performScroll(startX: Float, startY: Float, dx: Float, dy: Float) {
        val (sx, sy) = clampToDisplay(startX, startY)
        val (ex, ey) = clampToDisplay(sx + dx, sy + dy)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 185L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    override fun performHome() {
        performGlobalAction(GLOBAL_ACTION_HOME)
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
    }

    override fun performBack() {
        performGlobalAction(GLOBAL_ACTION_BACK)
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
    }

    override fun performSwitchRecentApp(direction: Int) {
        TrackingStateBus.emitCursorPulse()
        triggerHapticPulse(heavy = false)
        serviceScope.launch {
            performGlobalAction(GLOBAL_ACTION_RECENTS)
            delay(360L)
            val dm = resources.displayMetrics
            val midY = dm.heightPixels * 0.5f
            val startX = if (direction >= 0) dm.widthPixels * 0.28f else dm.widthPixels * 0.72f
            val endX = if (direction >= 0) dm.widthPixels * 0.78f else dm.widthPixels * 0.22f
            val swipePath = Path().apply {
                moveTo(startX, midY)
                lineTo(endX, midY)
            }
            val swipe = GestureDescription.StrokeDescription(swipePath, 0L, 190L)
            dispatchGesture(GestureDescription.Builder().addStroke(swipe).build(), null, null)
            delay(320L)
            // Tap centered card to bring switched recent app to foreground
            performTap(dm.widthPixels * 0.5f, dm.heightPixels * 0.5f)
        }
    }

    override fun performScreenshot() {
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
                val scrollRightPath = Path().apply {
                    moveTo(dm.widthPixels * 0.18f, dm.heightPixels * 0.5f)
                    lineTo(dm.widthPixels * 0.88f, dm.heightPixels * 0.5f)
                }
                dispatchGesture(
                    GestureDescription.Builder()
                        .addStroke(GestureDescription.StrokeDescription(scrollRightPath, 0L, 160L))
                        .build(),
                    null,
                    null,
                )
                delay(320L)
                rootInActiveWindow?.let { root ->
                    findClearAllNode(root)?.let { node ->
                        clickedClear = clickNodeOrParent(node)
                    }
                }
            }

            delay(460L)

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
        private val CLEAR_ALL_KEYWORDS = listOf(
            "clear all",
            "close all",
            "dismiss all",
            "clear apps",
            "clear background",
        )
    }
}
