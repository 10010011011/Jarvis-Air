package com.example.engine

import com.example.model.CursorMode
import com.example.model.GestureType
import com.example.model.LandmarkPoint
import com.example.model.TrackingSettings
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

sealed interface GestureEvent {
    data class Tap(val x: Float, val y: Float) : GestureEvent
    data class LongPress(val x: Float, val y: Float) : GestureEvent
    data class DragStart(val x: Float, val y: Float) : GestureEvent
    data class DragMove(val x: Float, val y: Float) : GestureEvent
    data class DragEnd(val x: Float, val y: Float) : GestureEvent
    data class Scroll(val startX: Float, val startY: Float, val dx: Float, val dy: Float) : GestureEvent
    data class VolumeStep(val direction: Int) : GestureEvent
    data object Home : GestureEvent
    data object SystemBack : GestureEvent
    data class SwitchRecentApp(val direction: Int) : GestureEvent
    data object AppSwitcherFlick : GestureEvent
    data object TakeScreenshot : GestureEvent
    data object ActivateVoice : GestureEvent
    data class ClutchToggled(val paused: Boolean) : GestureEvent
}

data class ClassifierOutput(
    val cursorX: Float,
    val cursorY: Float,
    val cursorMode: CursorMode,
    val holdProgress: Float = 0f,
    val activeGestureLabel: String = "Hover",
    val events: List<GestureEvent> = emptyList(),
    val isPaused: Boolean = false,
)

private enum class HandPose {
    UNKNOWN,
    /** Loose / resting hand: nothing extended and not a deliberate fist. Never triggers anything. */
    RELAXED,
    INDEX_POINT,
    PINCH,
    CLOSED_FIST,
    TWO_FINGERS_UP,
    TWO_FINGERS_DOWN,
    THREE_FINGERS,
    OPEN_PALM,
    OK_SIGN,
    SHAKA,
    THUMB_ONLY_LEFT,
    MIDDLE_PINCH,
}

private enum class FingerState { EXTENDED, HALF, CURLED }

private data class MotionSample(
    val x: Float,
    val y: Float,
    val timestampMs: Long,
)

/**
 * View-invariant 21-landmark hand gesture classifier & temporal state machine.
 *
 * Key accuracy mechanisms:
 * 1. Pose geometry uses MediaPipe *world* landmarks (metric 3D) when supplied, so front / back / side
 *    views of the hand give the same finger angles. Without them it falls back to aspect-corrected
 *    image landmarks. All thresholds scale against palm length.
 * 2. Fingers are tri-state (EXTENDED / HALF / CURLED) with hysteresis. A loose, relaxed hand is
 *    HALF and therefore matches nothing - it can no longer be mistaken for a fist or a pinch.
 * 3. Click is edge-triggered: fingers must be seen apart, then snap together. A resting thumb that
 *    happens to sit near the index finger never clicks. The aim point is rewound to where the cursor
 *    was before the fingers started closing, so the click lands on the target.
 * 4. Grab needs a tight fist that was preceded by an open / pointing hand (armed) and a short hold.
 * 5. Cursor = One Euro filter in screen-normalised units (unit-correct) + a "leash" dead-zone.
 * 6. Short tracking drop-outs are bridged (grace period) instead of dropping drags and pinches.
 */
class HandGestureClassifier {

    @Volatile
    var settings: TrackingSettings = TrackingSettings()

    private val mapper = ErgonomicCoordinateMapper()
    private val cursorFilter = OneEuroFilter2D(
        minCutoff = settings.oneEuroMinCutoff,
        beta = settings.oneEuroBeta,
        dCutoff = 2.0f,
        microDeadzonePx = 0f,
    )
    private val leash = StickyLeash2D()

    private var isPausedByClutch: Boolean = false
    @Volatile
    private var dragEndPending: Boolean = false

    // Cursor pipeline state
    private var lastCursorX: Float = 0f
    private var lastCursorY: Float = 0f
    private var cursorInitialized: Boolean = false
    private var cursorFrozen: Boolean = false
    private var lastCursorUpdateMs: Long = 0L
    private var lastUsingKnuckle: Boolean = false
    private var trackOffsetX: Float = 0f
    private var trackOffsetY: Float = 0f
    private val posHistory = ArrayDeque<MotionSample>()

    // Hand presence
    private var lastMode: CursorMode = CursorMode.HIDDEN
    private var lostSinceMs: Long = 0L

    // Debounce / hysteresis
    private var candidatePose: HandPose = HandPose.UNKNOWN
    private var candidateFrames: Int = 0
    private var stablePose: HandPose = HandPose.UNKNOWN
    private val fingerMemory = Array(4) { FingerState.HALF }
    private var lastOpenHandMs: Long = Long.MIN_VALUE / 2

    // Pinch state (Quick Pinch Tap vs Pinch-and-Hold Long Press)
    private var isPinching: Boolean = false
    private var pinchStartMs: Long = 0L
    private var pinchLongPressFired: Boolean = false
    private var pinchAnchorX: Float = 0f
    private var pinchAnchorY: Float = 0f
    private var lastFingersApartMs: Long = Long.MIN_VALUE / 2

    // Dwell click (optional)
    private var dwellOriginX: Float = Float.NaN
    private var dwellOriginY: Float = Float.NaN
    private var dwellStartMs: Long = 0L
    private var dwellFired: Boolean = false

    // Fist drag state
    private var fistStartMs: Long = 0L
    private var isDragging: Boolean = false
    private var lastDragDispatchMs: Long = 0L

    // Two-finger swipe (fingers up) / scroll (fingers down)
    private val swipeHistory = ArrayDeque<MotionSample>()
    private var lastSwipeMs: Long = 0L
    private var scrollOriginY: Float = Float.NaN
    private var lastScrollDispatchMs: Long = 0L

    // Three-finger volume state
    private var volumeRefY: Float = Float.NaN
    private var lastVolumeStepMs: Long = 0L

    // Open palm kinematics (clutch stillness, push Home, flicks)
    private val palmHistory = ArrayDeque<MotionSample>()
    private var palmStillStartMs: Long = 0L
    private var palmStillOriginX: Float = 0f
    private var palmStillOriginY: Float = 0f
    private var clutchTriggeredInHold: Boolean = false
    private var palmOpenSinceMs: Long = 0L

    // Thumb flick left (legacy System Back)
    private val thumbHistory = ArrayDeque<MotionSample>()

    // Hold timers (OK Screenshot, Shaka Voice, Middle-pinch Back)
    private var okHoldStartMs: Long = 0L
    private var okFiredInHold: Boolean = false
    private var shakaHoldStartMs: Long = 0L
    private var shakaFiredInHold: Boolean = false
    private var middlePinchStartMs: Long = 0L
    private var middleFiredInHold: Boolean = false

    // Per-action cooldowns
    private var lastGlobalActionMs: Long = 0L
    private var lastScreenshotMs: Long = 0L
    private var lastVoiceMs: Long = 0L
    private var lastBackMs: Long = 0L

    fun applySettings(newSettings: TrackingSettings) {
        settings = newSettings
        mapper.insetX = newSettings.innerBoxInsetX
        mapper.insetY = newSettings.innerBoxInsetY
        cursorFilter.updateParameters(
            minCutoff = newSettings.oneEuroMinCutoff,
            beta = newSettings.oneEuroBeta,
        )
    }

    fun setPausedManually(paused: Boolean) {
        isPausedByClutch = paused
        if (paused) {
            if (isDragging) dragEndPending = true
            cancelActiveTransientStates()
        }
    }

    fun resetTracking() {
        cursorFilter.reset()
        leash.reset()
        posHistory.clear()
        cursorInitialized = false
        cursorFrozen = false
        cancelActiveTransientStates()
        candidatePose = HandPose.UNKNOWN
        candidateFrames = 0
        stablePose = HandPose.UNKNOWN
        palmHistory.clear()
        thumbHistory.clear()
        swipeHistory.clear()
        palmStillStartMs = 0L
        palmOpenSinceMs = 0L
        clutchTriggeredInHold = false
        lostSinceMs = 0L
    }

    private fun cancelActiveTransientStates() {
        isPinching = false
        pinchLongPressFired = false
        fistStartMs = 0L
        isDragging = false
        scrollOriginY = Float.NaN
        volumeRefY = Float.NaN
        okHoldStartMs = 0L
        okFiredInHold = false
        shakaHoldStartMs = 0L
        shakaFiredInHold = false
        middlePinchStartMs = 0L
        middleFiredInHold = false
        dwellOriginX = Float.NaN
        dwellOriginY = Float.NaN
        dwellStartMs = 0L
        dwellFired = false
    }

    /**
     * Called when the tracker reports no hand. Short drop-outs are bridged: nothing is cancelled and
     * the HUD stays put. Only after [HAND_LOST_GRACE_MS] are drags released and gestures abandoned.
     */
    fun onHandLost(timestampMs: Long): ClassifierOutput {
        val events = ArrayList<GestureEvent>(1)
        if (dragEndPending) {
            dragEndPending = false
            events += GestureEvent.DragEnd(lastCursorX, lastCursorY)
        }
        if (lostSinceMs == 0L) lostSinceMs = timestampMs
        val lostFor = timestampMs - lostSinceMs
        var mode = lastMode
        if (lostFor > HAND_LOST_GRACE_MS) {
            if (isDragging) {
                isDragging = false
                events += GestureEvent.DragEnd(lastCursorX, lastCursorY)
            }
            cancelActiveTransientStates()
            candidatePose = HandPose.UNKNOWN
            candidateFrames = 0
            stablePose = HandPose.UNKNOWN
            palmHistory.clear()
            thumbHistory.clear()
            swipeHistory.clear()
            palmStillStartMs = 0L
            palmOpenSinceMs = 0L
            clutchTriggeredInHold = false
            cursorFrozen = false
            if (lostFor > FILTER_RESET_AFTER_MS) {
                cursorFilter.reset()
                leash.reset()
                posHistory.clear()
                cursorInitialized = false
            }
            mode = CursorMode.HIDDEN
        }
        if (isPausedByClutch) mode = CursorMode.PAUSED
        lastMode = mode
        return ClassifierOutput(
            cursorX = lastCursorX,
            cursorY = lastCursorY,
            cursorMode = mode,
            activeGestureLabel = when {
                isPausedByClutch -> "Paused (Clutch)"
                lostFor <= HAND_LOST_GRACE_MS -> "Re-acquiring Hand"
                else -> "No Hand"
            },
            events = events,
            isPaused = isPausedByClutch,
        )
    }

    /**
     * @param landmarks normalised image landmarks (x, y in 0..1 of the camera frame, un-mirrored).
     * @param aspectRatio frame width / height, used to make image distances isotropic.
     * @param worldLandmarks optional MediaPipe metric 3D landmarks (view-invariant pose geometry).
     */
    fun processFrame(
        landmarks: List<LandmarkPoint>,
        timestampMs: Long,
        screenWidthPx: Int,
        screenHeightPx: Int,
        aspectRatio: Float = 1f,
        density: Float = DEFAULT_DENSITY,
        worldLandmarks: List<LandmarkPoint>? = null,
    ): ClassifierOutput {
        if (landmarks.size < 21) return onHandLost(timestampMs)
        lostSinceMs = 0L

        val events = ArrayList<GestureEvent>(2)
        if (dragEndPending) {
            dragEndPending = false
            events += GestureEvent.DragEnd(lastCursorX, lastCursorY)
        }
        val screenW = screenWidthPx.coerceAtLeast(1).toFloat()
        val screenH = screenHeightPx.coerceAtLeast(1).toFloat()

        val flat = if (abs(aspectRatio - 1f) < 0.001f) {
            landmarks
        } else {
            landmarks.map { LandmarkPoint(it.x * aspectRatio, it.y, it.z * aspectRatio) }
        }
        val geo = if (worldLandmarks != null && worldLandmarks.size >= 21) worldLandmarks else flat
        val palmScale = dist3(geo[0], geo[9]).coerceAtLeast(MIN_PALM_SCALE)
        val pinchRatio = dist3(geo[4], geo[8]) / palmScale

        val rawPose = classifyInstantPose(geo, flat, palmScale, pinchRatio)
        updateStablePose(rawPose)

        // Remember when the hand was last clearly open / pointing (arms grab) and when fingers were apart (arms click)
        if (stablePose == HandPose.OPEN_PALM || stablePose == HandPose.INDEX_POINT ||
            stablePose == HandPose.TWO_FINGERS_UP || stablePose == HandPose.TWO_FINGERS_DOWN ||
            stablePose == HandPose.THREE_FINGERS
        ) {
            lastOpenHandMs = timestampMs
        }
        if (pinchRatio > PINCH_APART_RATIO) lastFingersApartMs = timestampMs

        // Palm center (normalized mirrored X) for macro motion & clutch stillness
        val palmCenterX = 1f - ((landmarks[0].x + landmarks[9].x) * 0.5f)
        val palmCenterY = (landmarks[0].y + landmarks[9].y) * 0.5f

        // 1. Open Palm Clutch (works BOTH when active AND when paused)
        var holdProgress = 0f
        if (stablePose == HandPose.OPEN_PALM && GestureType.PALM_CLUTCH in settings.enabledGestures) {
            if (palmStillStartMs == 0L) {
                palmStillStartMs = timestampMs
                palmStillOriginX = palmCenterX
                palmStillOriginY = palmCenterY
                clutchTriggeredInHold = false
            } else {
                val drift = hypot(palmCenterX - palmStillOriginX, palmCenterY - palmStillOriginY)
                if (drift > 0.055f) {
                    palmStillStartMs = timestampMs
                    palmStillOriginX = palmCenterX
                    palmStillOriginY = palmCenterY
                } else if (!clutchTriggeredInHold) {
                    val elapsed = timestampMs - palmStillStartMs
                    holdProgress = (elapsed.toFloat() / settings.clutchHoldMs.toFloat()).coerceIn(0f, 1f)
                    if (elapsed >= settings.clutchHoldMs) {
                        isPausedByClutch = !isPausedByClutch
                        clutchTriggeredInHold = true
                        holdProgress = 0f
                        if (isDragging) events += GestureEvent.DragEnd(lastCursorX, lastCursorY)
                        cancelActiveTransientStates()
                        events += GestureEvent.ClutchToggled(isPausedByClutch)
                    }
                }
            }
        } else {
            palmStillStartMs = 0L
            clutchTriggeredInHold = false
        }

        if (isPausedByClutch) {
            lastMode = CursorMode.PAUSED
            return ClassifierOutput(
                cursorX = lastCursorX,
                cursorY = lastCursorY,
                cursorMode = CursorMode.PAUSED,
                holdProgress = holdProgress,
                activeGestureLabel = if (holdProgress > 0.05f) "Waking Clutch..." else "Paused (Clutch)",
                events = events,
                isPaused = true,
            )
        }

        // 2. Cursor tracking ---------------------------------------------------------------------
        // Freeze the cursor whenever the hand is not deliberately pointing: while the fingers close
        // for a pinch, while a (not yet started) grab forms, and while the hand rests loosely.
        val nearPinch = pinchRatio < NEAR_PINCH_RATIO &&
            (
                stablePose == HandPose.INDEX_POINT || stablePose == HandPose.PINCH ||
                    stablePose == HandPose.UNKNOWN || rawPose == HandPose.PINCH
                )
        val restingHand = stablePose == HandPose.RELAXED ||
            (stablePose == HandPose.CLOSED_FIST && !isDragging)
        val freezeCursor = isPinching || nearPinch || restingHand

        if (freezeCursor) {
            if (!cursorFrozen) {
                cursorFrozen = true
                // Rewind to where the cursor was just before the fingers started to move
                anchorBefore(timestampMs - ANCHOR_REWIND_MS)?.let { (ax, ay) ->
                    lastCursorX = ax
                    lastCursorY = ay
                }
            }
        } else {
            cursorFrozen = false
            val usingKnuckle = isDragging
            val track = if (usingKnuckle) landmarks[9] else landmarks[8]
            updateCursor(track, usingKnuckle, timestampMs, screenW, screenH, density)
        }

        // 3. Fist drag release if pose exited fist
        if (isDragging && stablePose != HandPose.CLOSED_FIST) {
            isDragging = false
            fistStartMs = 0L
            events += GestureEvent.DragEnd(lastCursorX, lastCursorY)
        }

        // 4. Pinch state machine (Tap on release / Long Press on hold) -----------------------------
        if (!isPinching) {
            val closingFromApart = timestampMs - lastFingersApartMs <= PINCH_APART_WINDOW_MS
            val engage = closingFromApart && pinchRatio < PINCH_ENGAGE_MAX_RATIO &&
                (
                    stablePose == HandPose.PINCH ||
                        (rawPose == HandPose.PINCH && pinchRatio < PINCH_FAST_ENGAGE_RATIO)
                    )
            if (engage) {
                isPinching = true
                pinchStartMs = timestampMs
                pinchLongPressFired = false
                pinchAnchorX = lastCursorX
                pinchAnchorY = lastCursorY
            }
        } else {
            val movedOn = stablePose != HandPose.PINCH && stablePose != HandPose.INDEX_POINT &&
                stablePose != HandPose.UNKNOWN && stablePose != HandPose.RELAXED
            if (movedOn) {
                // Hand became a different confirmed gesture (OK sign, fist, ...): abandon silently
                isPinching = false
                pinchLongPressFired = false
            } else if (pinchRatio > PINCH_RELEASE_RATIO) {
                val duration = timestampMs - pinchStartMs
                isPinching = false
                if (!pinchLongPressFired &&
                    duration >= MIN_TAP_MS &&
                    duration < settings.pinchLongPressMs &&
                    GestureType.QUICK_PINCH in settings.enabledGestures
                ) {
                    events += GestureEvent.Tap(pinchAnchorX, pinchAnchorY)
                }
                pinchLongPressFired = false
            }
        }
        if (isPinching && !pinchLongPressFired && GestureType.PINCH_LONG_PRESS in settings.enabledGestures) {
            val held = timestampMs - pinchStartMs
            if (held > 150L) {
                holdProgress = (held.toFloat() / settings.pinchLongPressMs.toFloat()).coerceIn(0f, 1f)
            }
            if (held >= settings.pinchLongPressMs) {
                pinchLongPressFired = true
                holdProgress = 0f
                events += GestureEvent.LongPress(pinchAnchorX, pinchAnchorY)
            }
        }

        // Reset non-matching hold timers
        if (stablePose != HandPose.OK_SIGN) {
            okHoldStartMs = 0L
            okFiredInHold = false
        }
        if (stablePose != HandPose.SHAKA) {
            shakaHoldStartMs = 0L
            shakaFiredInHold = false
        }
        if (stablePose != HandPose.MIDDLE_PINCH) {
            middlePinchStartMs = 0L
            middleFiredInHold = false
        }
        if (stablePose != HandPose.TWO_FINGERS_UP) swipeHistory.clear()
        if (stablePose != HandPose.TWO_FINGERS_DOWN) scrollOriginY = Float.NaN
        if (stablePose != HandPose.THREE_FINGERS) volumeRefY = Float.NaN
        if (stablePose != HandPose.OPEN_PALM) {
            palmHistory.clear()
            palmOpenSinceMs = 0L
        }
        if (stablePose != HandPose.THUMB_ONLY_LEFT) thumbHistory.clear()
        if (stablePose != HandPose.CLOSED_FIST) fistStartMs = 0L
        if (stablePose != HandPose.INDEX_POINT || cursorFrozen) resetDwell()

        // 5. Evaluate active pose actions ------------------------------------------------------------
        var cursorMode = CursorMode.HOVER
        var activeLabel = "Air Mouse"

        when (stablePose) {
            HandPose.PINCH -> {
                cursorMode = CursorMode.DRAG
                activeLabel = "Pinch"
            }

            HandPose.CLOSED_FIST -> {
                if (GestureType.CLOSED_FIST_DRAG in settings.enabledGestures) {
                    val armed = timestampMs - lastOpenHandMs <= FIST_ARM_WINDOW_MS
                    if (isDragging) {
                        cursorMode = CursorMode.DRAG
                        activeLabel = "Dragging"
                        if (timestampMs - lastDragDispatchMs >= 45L) {
                            lastDragDispatchMs = timestampMs
                            events += GestureEvent.DragMove(lastCursorX, lastCursorY)
                        }
                    } else if (armed) {
                        cursorMode = CursorMode.DRAG
                        if (fistStartMs == 0L) fistStartMs = timestampMs
                        val elapsed = timestampMs - fistStartMs
                        holdProgress = (elapsed.toFloat() / FIST_GRAB_HOLD_MS.toFloat()).coerceIn(0f, 1f)
                        if (elapsed >= FIST_GRAB_HOLD_MS) {
                            isDragging = true
                            lastDragDispatchMs = timestampMs
                            holdProgress = 0f
                            events += GestureEvent.DragStart(lastCursorX, lastCursorY)
                            activeLabel = "Grabbed (Drag)"
                        } else {
                            activeLabel = "Hold Fist to Grab"
                        }
                    } else {
                        // Resting / loose fist that was never preceded by an open hand: ignore
                        fistStartMs = 0L
                        activeLabel = "Resting Fist (open hand first to grab)"
                    }
                }
            }

            HandPose.TWO_FINGERS_UP -> {
                if (GestureType.TWO_FINGER_SCROLL in settings.enabledGestures) {
                    cursorMode = CursorMode.SCROLL
                    activeLabel = "Swipe (flick left/right)"
                    val midX = 1f - ((landmarks[8].x + landmarks[12].x) * 0.5f)
                    val midY = (landmarks[8].y + landmarks[12].y) * 0.5f
                    swipeHistory.addLast(MotionSample(midX, midY, timestampMs))
                    while (swipeHistory.isNotEmpty() && timestampMs - swipeHistory.first().timestampMs > SWIPE_WINDOW_MS) {
                        swipeHistory.removeFirst()
                    }
                    if (swipeHistory.size >= 2 && timestampMs - lastSwipeMs >= SWIPE_COOLDOWN_MS) {
                        val oldest = swipeHistory.first()
                        val dtSec = ((timestampMs - oldest.timestampMs) / 1000f).coerceAtLeast(0.04f)
                        val dx = midX - oldest.x
                        val dy = midY - oldest.y
                        if (abs(dx) >= SWIPE_MIN_DX && abs(dx) / dtSec >= SWIPE_MIN_SPEED && abs(dx) > abs(dy) * 1.3f) {
                            val dir = if (dx > 0f) 1f else -1f
                            events += GestureEvent.Scroll(
                                startX = screenW * (0.5f - 0.28f * dir),
                                startY = screenH * 0.5f,
                                dx = dir * screenW * 0.56f,
                                dy = 0f,
                            )
                            lastSwipeMs = timestampMs
                            swipeHistory.clear()
                            activeLabel = if (dir > 0f) "Swipe Right" else "Swipe Left"
                        }
                    }
                }
            }

            HandPose.TWO_FINGERS_DOWN -> {
                if (GestureType.TWO_FINGER_SCROLL in settings.enabledGestures) {
                    cursorMode = CursorMode.SCROLL
                    activeLabel = "Scroll (move up/down)"
                    val midY = (landmarks[8].y + landmarks[12].y) * 0.5f
                    if (scrollOriginY.isNaN()) {
                        scrollOriginY = midY
                    } else {
                        val dyNorm = midY - scrollOriginY
                        if (timestampMs - lastScrollDispatchMs >= SCROLL_INTERVAL_MS && abs(dyNorm) > SCROLL_MIN_DY) {
                            val swipeDy = (dyNorm * screenH * 1.6f).coerceIn(-screenH * 0.42f, screenH * 0.42f)
                            events += GestureEvent.Scroll(
                                startX = screenW * 0.5f,
                                startY = screenH * 0.5f,
                                dx = 0f,
                                dy = swipeDy,
                            )
                            scrollOriginY = midY
                            lastScrollDispatchMs = timestampMs
                            activeLabel = if (dyNorm > 0f) "Scroll Up" else "Scroll Down"
                        }
                    }
                }
            }

            HandPose.THREE_FINGERS -> {
                if (GestureType.THREE_FINGER_VOLUME in settings.enabledGestures) {
                    cursorMode = CursorMode.SCROLL
                    activeLabel = "Volume Control"
                    val avgY = (landmarks[8].y + landmarks[12].y + landmarks[16].y) / 3f
                    if (volumeRefY.isNaN()) {
                        volumeRefY = avgY
                    } else if (timestampMs - lastVolumeStepMs >= 130L) {
                        val dy = avgY - volumeRefY
                        if (dy <= -0.042f) {
                            events += GestureEvent.VolumeStep(+1)
                            volumeRefY = avgY
                            lastVolumeStepMs = timestampMs
                            activeLabel = "Volume Up"
                        } else if (dy >= 0.042f) {
                            events += GestureEvent.VolumeStep(-1)
                            volumeRefY = avgY
                            lastVolumeStepMs = timestampMs
                            activeLabel = "Volume Down"
                        }
                    }
                }
            }

            HandPose.OPEN_PALM -> {
                activeLabel = if (holdProgress > 0.1f) "Hold to Pause..." else "Open Palm"
                if (palmOpenSinceMs == 0L) palmOpenSinceMs = timestampMs
                palmHistory.addLast(MotionSample(palmCenterX, palmCenterY, timestampMs))
                while (palmHistory.isNotEmpty() && timestampMs - palmHistory.first().timestampMs > 220L) {
                    palmHistory.removeFirst()
                }
                if (palmHistory.size >= 2 && (timestampMs - lastGlobalActionMs) >= settings.gestureCooldownMs) {
                    val oldest = palmHistory.first()
                    // Flicks only count when the palm was already open before the motion started, so
                    // lifting a hand into view (or lowering it out of view) never fires an action.
                    val armed = oldest.timestampMs - palmOpenSinceMs >= PALM_ARM_MS
                    val dtSec = ((timestampMs - oldest.timestampMs) / 1000f).coerceAtLeast(0.04f)
                    val dx = palmCenterX - oldest.x
                    val dy = palmCenterY - oldest.y
                    val vx = dx / dtSec
                    val vy = dy / dtSec

                    if (armed && dy > 0.14f && vy > 0.95f && abs(dy) > abs(dx) * 1.4f &&
                        GestureType.PALM_PUSH_HOME in settings.enabledGestures
                    ) {
                        events += GestureEvent.Home
                        lastGlobalActionMs = timestampMs
                        palmHistory.clear()
                        palmStillStartMs = 0L
                        activeLabel = "Minimize (Home)"
                    } else if (armed && dy < -0.14f && vy < -0.95f && abs(dy) > abs(dx) * 1.4f &&
                        GestureType.PALM_SWIPE_RECENTS in settings.enabledGestures
                    ) {
                        events += GestureEvent.AppSwitcherFlick
                        lastGlobalActionMs = timestampMs
                        palmHistory.clear()
                        palmStillStartMs = 0L
                        activeLabel = "App Switcher"
                    } else if (armed && abs(dx) > 0.16f && abs(vx) > 1.05f && abs(dx) > abs(dy) * 1.4f &&
                        GestureType.PALM_SWIPE_RECENTS in settings.enabledGestures
                    ) {
                        events += GestureEvent.SwitchRecentApp(if (dx > 0f) 1 else -1)
                        lastGlobalActionMs = timestampMs
                        palmHistory.clear()
                        palmStillStartMs = 0L
                        activeLabel = if (dx > 0f) "Next Recent App" else "Prev Recent App"
                    }
                }
            }

            HandPose.THUMB_ONLY_LEFT -> {
                activeLabel = "Thumb Ready (Back)"
                if (GestureType.THUMB_FLICK_BACK in settings.enabledGestures) {
                    val thumbX = 1f - landmarks[4].x
                    val thumbY = landmarks[4].y
                    thumbHistory.addLast(MotionSample(thumbX, thumbY, timestampMs))
                    while (thumbHistory.isNotEmpty() && timestampMs - thumbHistory.first().timestampMs > 200L) {
                        thumbHistory.removeFirst()
                    }
                    if (thumbHistory.size >= 2 && (timestampMs - lastBackMs) >= settings.gestureCooldownMs) {
                        val oldest = thumbHistory.first()
                        val dtSec = ((timestampMs - oldest.timestampMs) / 1000f).coerceAtLeast(0.04f)
                        val dx = thumbX - oldest.x
                        val dy = thumbY - oldest.y
                        val vx = dx / dtSec
                        if (dx < -0.10f && vx < -0.75f && abs(dx) > abs(dy) * 1.3f) {
                            events += GestureEvent.SystemBack
                            lastBackMs = timestampMs
                            thumbHistory.clear()
                            activeLabel = "System Back"
                        }
                    }
                }
            }

            HandPose.MIDDLE_PINCH -> {
                activeLabel = "Back (thumb + middle)"
                if (GestureType.THUMB_FLICK_BACK in settings.enabledGestures) {
                    cursorMode = CursorMode.DRAG
                    if (middlePinchStartMs == 0L) {
                        middlePinchStartMs = timestampMs
                        middleFiredInHold = false
                    }
                    if (!middleFiredInHold &&
                        timestampMs - middlePinchStartMs >= MIDDLE_PINCH_HOLD_MS &&
                        timestampMs - lastBackMs >= settings.gestureCooldownMs
                    ) {
                        middleFiredInHold = true
                        lastBackMs = timestampMs
                        events += GestureEvent.SystemBack
                        activeLabel = "System Back"
                    }
                }
            }

            HandPose.OK_SIGN -> {
                if (GestureType.OK_SCREENSHOT in settings.enabledGestures) {
                    cursorMode = CursorMode.DRAG
                    if (okHoldStartMs == 0L) {
                        okHoldStartMs = timestampMs
                        okFiredInHold = false
                    }
                    if (!okFiredInHold && (timestampMs - lastScreenshotMs) >= 1200L) {
                        val elapsed = timestampMs - okHoldStartMs
                        holdProgress = (elapsed.toFloat() / settings.okHoldMs.toFloat()).coerceIn(0f, 1f)
                        activeLabel = "Screenshot Hold"
                        if (elapsed >= settings.okHoldMs) {
                            okFiredInHold = true
                            lastScreenshotMs = timestampMs
                            holdProgress = 0f
                            events += GestureEvent.TakeScreenshot
                            activeLabel = "Screenshot Captured"
                        }
                    }
                }
            }

            HandPose.SHAKA -> {
                if (GestureType.SHAKA_VOICE in settings.enabledGestures) {
                    cursorMode = CursorMode.VOICE
                    if (shakaHoldStartMs == 0L) {
                        shakaHoldStartMs = timestampMs
                        shakaFiredInHold = false
                    }
                    if (!shakaFiredInHold && (timestampMs - lastVoiceMs) >= 1400L) {
                        val elapsed = timestampMs - shakaHoldStartMs
                        holdProgress = (elapsed.toFloat() / settings.shakaHoldMs.toFloat()).coerceIn(0f, 1f)
                        activeLabel = "Voice Trigger Hold"
                        if (elapsed >= settings.shakaHoldMs) {
                            shakaFiredInHold = true
                            lastVoiceMs = timestampMs
                            holdProgress = 0f
                            events += GestureEvent.ActivateVoice
                            activeLabel = "Listening..."
                        }
                    }
                }
            }

            HandPose.INDEX_POINT -> {
                cursorMode = CursorMode.HOVER
                activeLabel = "Air Mouse"
                if (!cursorFrozen && settings.dwellClickMs > 0L &&
                    GestureType.QUICK_PINCH in settings.enabledGestures
                ) {
                    val dwellProgress = updateDwell(timestampMs, density, events)
                    if (dwellProgress > 0.05f) {
                        holdProgress = dwellProgress
                        activeLabel = "Dwell Click"
                    }
                }
            }

            HandPose.RELAXED -> {
                cursorMode = CursorMode.HOVER
                activeLabel = "Relaxed (idle)"
            }

            HandPose.UNKNOWN -> {
                cursorMode = CursorMode.HOVER
                activeLabel = "Tracking"
            }
        }

        if (isPinching) {
            cursorMode = CursorMode.DRAG
            activeLabel = if (pinchLongPressFired) "Long Press" else "Pinch"
        }

        lastMode = cursorMode
        return ClassifierOutput(
            cursorX = lastCursorX,
            cursorY = lastCursorY,
            cursorMode = cursorMode,
            holdProgress = holdProgress,
            activeGestureLabel = activeLabel,
            events = events,
            isPaused = false,
        )
    }

    // -------------------------------------------------------------------------------------------------
    // Cursor helpers
    // -------------------------------------------------------------------------------------------------

    private fun updateCursor(
        track: LandmarkPoint,
        usingKnuckle: Boolean,
        timestampMs: Long,
        screenW: Float,
        screenH: Float,
        density: Float,
    ) {
        val (mx, my) = mapper.mapToNormalized(track.x, track.y)
        if (!cursorInitialized) {
            trackOffsetX = 0f
            trackOffsetY = 0f
            lastUsingKnuckle = usingKnuckle
        } else if (usingKnuckle != lastUsingKnuckle) {
            // Switching tracked landmark (fingertip <-> knuckle): keep the cursor exactly where it is
            trackOffsetX = lastCursorX / screenW - mx
            trackOffsetY = lastCursorY / screenH - my
            lastUsingKnuckle = usingKnuckle
        } else if (!usingKnuckle && (trackOffsetX != 0f || trackOffsetY != 0f)) {
            // After a drag, glide the offset back to zero so the cursor re-syncs with the fingertip
            val dtSec = (timestampMs - lastCursorUpdateMs).coerceIn(1L, 250L) / 1000f
            val decay = exp(-dtSec / OFFSET_DECAY_TAU_SEC)
            trackOffsetX *= decay
            trackOffsetY *= decay
            if (abs(trackOffsetX) < 0.0005f && abs(trackOffsetY) < 0.0005f) {
                trackOffsetX = 0f
                trackOffsetY = 0f
            }
        }
        lastCursorUpdateMs = timestampMs

        val nx = (mx + trackOffsetX).coerceIn(0f, 1f)
        val ny = (my + trackOffsetY).coerceIn(0f, 1f)
        val (fx, fy) = cursorFilter.filter(nx, ny, timestampMs)
        val radiusPx = (settings.stickyRadiusDp * density).coerceAtLeast(0f)
        val (lx, ly) = leash.apply(fx * screenW, fy * screenH, timestampMs, radiusPx)
        lastCursorX = lx
        lastCursorY = ly
        cursorInitialized = true

        posHistory.addLast(MotionSample(lx, ly, timestampMs))
        while (posHistory.size > 1 && timestampMs - posHistory.first().timestampMs > POS_HISTORY_MS) {
            posHistory.removeFirst()
        }
    }

    private fun anchorBefore(timestampMs: Long): Pair<Float, Float>? {
        var best: MotionSample? = null
        for (sample in posHistory) {
            if (sample.timestampMs <= timestampMs) best = sample else break
        }
        return best?.let { it.x to it.y }
    }

    private fun resetDwell() {
        dwellOriginX = Float.NaN
        dwellOriginY = Float.NaN
        dwellStartMs = 0L
        dwellFired = false
    }

    /** Optional dwell-click: hold the pointing finger still over a target. Returns progress 0..1. */
    private fun updateDwell(timestampMs: Long, density: Float, events: MutableList<GestureEvent>): Float {
        val radius = DWELL_RADIUS_DP * density
        if (dwellOriginX.isNaN()) {
            dwellOriginX = lastCursorX
            dwellOriginY = lastCursorY
            dwellStartMs = timestampMs
            dwellFired = false
            return 0f
        }
        val drift = hypot(lastCursorX - dwellOriginX, lastCursorY - dwellOriginY)
        if (drift > radius * (if (dwellFired) 2.2f else 1f)) {
            dwellOriginX = lastCursorX
            dwellOriginY = lastCursorY
            dwellStartMs = timestampMs
            dwellFired = false
            return 0f
        }
        if (dwellFired) return 0f
        val progress = ((timestampMs - dwellStartMs).toFloat() / settings.dwellClickMs.toFloat()).coerceIn(0f, 1f)
        if (progress >= 1f) {
            dwellFired = true
            events += GestureEvent.Tap(dwellOriginX, dwellOriginY)
            return 0f
        }
        return progress
    }

    // -------------------------------------------------------------------------------------------------
    // Pose classification
    // -------------------------------------------------------------------------------------------------

    private fun updateStablePose(rawPose: HandPose) {
        if (rawPose == stablePose) {
            candidatePose = rawPose
            candidateFrames = 0
            return
        }
        if (rawPose == candidatePose) {
            candidateFrames++
        } else {
            candidatePose = rawPose
            candidateFrames = 1
        }
        val framesNeeded = if (stablePose in STICKY_POSES) EXIT_FRAMES_STICKY else ENTER_FRAMES
        if (candidateFrames >= framesNeeded) {
            stablePose = rawPose
            candidateFrames = 0
        }
    }

    private fun classifyInstantPose(
        geo: List<LandmarkPoint>,
        flat: List<LandmarkPoint>,
        palmScale: Float,
        pinchRatio: Float,
    ): HandPose {
        val index = fingerState(geo, 0, mcp = 5, pip = 6, tip = 8, palmScale = palmScale)
        val middle = fingerState(geo, 1, mcp = 9, pip = 10, tip = 12, palmScale = palmScale)
        val ring = fingerState(geo, 2, mcp = 13, pip = 14, tip = 16, palmScale = palmScale)
        val pinky = fingerState(geo, 3, mcp = 17, pip = 18, tip = 20, palmScale = palmScale)

        val indexExt = index == FingerState.EXTENDED
        val middleExt = middle == FingerState.EXTENDED
        val ringExt = ring == FingerState.EXTENDED
        val pinkyExt = pinky == FingerState.EXTENDED
        val allCurled = index == FingerState.CURLED && middle == FingerState.CURLED &&
            ring == FingerState.CURLED && pinky == FingerState.CURLED

        val thumbTipToIndexMcp = dist3(geo[4], geo[5]) / palmScale
        val thumbTipToMiddleMcp = dist3(geo[4], geo[9]) / palmScale
        val thumbStraightAngle = angle3(geo[2], geo[3], geo[4])
        val thumbExt = thumbTipToIndexMcp > 0.48f &&
            thumbTipToMiddleMcp > 0.65f &&
            thumbStraightAngle > 135f
        val thumbMiddleRatio = dist3(geo[4], geo[12]) / palmScale

        // 1. OK Sign: thumb+index circle AND middle, ring, pinky clearly extended
        if (pinchRatio < 0.34f && middleExt && ringExt && pinkyExt) return HandPose.OK_SIGN

        // 2. Back: thumb touches MIDDLE fingertip while index, ring, pinky stay up ("OK sign" on the middle finger)
        if (thumbMiddleRatio < MIDDLE_PINCH_RATIO && pinchRatio > 0.55f && indexExt && ringExt && pinkyExt) {
            return HandPose.MIDDLE_PINCH
        }

        // 3. Shaka / Call Me: thumb + pinky extended, index + middle + ring not extended
        if (thumbExt && pinkyExt && !indexExt && !middleExt && !ringExt) return HandPose.SHAKA

        // 4. Thumb-only left flick: thumb out pointing left (mirrored view), all four fingers tightly curled
        val thumbPointsLeftMirrored = (1f - flat[4].x) < (1f - flat[2].x) - (0.18f * dist2(flat[0], flat[9]).coerceAtLeast(MIN_PALM_SCALE))
        if (thumbExt && thumbPointsLeftMirrored && allCurled) return HandPose.THUMB_ONLY_LEFT

        // 5. Quick Pinch / Pinch-and-Hold: thumb+index close, index is NOT tightly curled (that would be a fist)
        if (pinchRatio < 0.34f && !(middleExt && ringExt && pinkyExt) && index != FingerState.CURLED) {
            return HandPose.PINCH
        }

        // 6. Open Palm: all four main fingers extended
        if (indexExt && middleExt && ringExt && pinkyExt) return HandPose.OPEN_PALM

        // 7. Three Fingers: index + middle + ring extended, pinky not
        if (indexExt && middleExt && ringExt && !pinkyExt) return HandPose.THREE_FINGERS

        // 8. Two Fingers: index + middle extended, ring + pinky not. Direction decides swipe vs scroll.
        if (indexExt && middleExt && !ringExt && !pinkyExt) {
            val vx = (flat[8].x + flat[12].x) * 0.5f - (flat[5].x + flat[9].x) * 0.5f
            val vy = (flat[8].y + flat[12].y) * 0.5f - (flat[5].y + flat[9].y) * 0.5f
            val len = hypot(vx, vy).coerceAtLeast(1e-4f)
            return when {
                vy / len < -0.5f -> HandPose.TWO_FINGERS_UP
                vy / len > 0.5f -> HandPose.TWO_FINGERS_DOWN
                else -> HandPose.UNKNOWN
            }
        }

        // 9. Index Finger Point: index extended, others not extended (loosely curled is fine)
        if (indexExt && !middleExt && !ringExt && !pinkyExt) return HandPose.INDEX_POINT

        // 10. Closed Fist: all four fingers TIGHTLY curled, thumb tucked
        val indexTipToWrist = dist3(geo[8], geo[0]) / palmScale
        val middleTipToWrist = dist3(geo[12], geo[0]) / palmScale
        if (allCurled && !thumbExt && indexTipToWrist < 1.25f && middleTipToWrist < 1.25f) {
            return HandPose.CLOSED_FIST
        }

        // 11. Nothing extended and not a deliberate fist => loose resting hand: inert
        if (!indexExt && !middleExt && !ringExt && !pinkyExt) return HandPose.RELAXED

        return HandPose.UNKNOWN
    }

    /** Tri-state finger posture with hysteresis, from 3D joint angle + tip distances (view-invariant). */
    private fun fingerState(
        g: List<LandmarkPoint>,
        slot: Int,
        mcp: Int,
        pip: Int,
        tip: Int,
        palmScale: Float,
    ): FingerState {
        val previous = fingerMemory[slot]
        val angle = angle3(g[mcp], g[pip], g[tip])
        val tipWrist = dist3(g[tip], g[0])
        val pipWrist = dist3(g[pip], g[0])
        val tipToMcp = dist3(g[tip], g[mcp]) / palmScale

        val extAngle = if (previous == FingerState.EXTENDED) EXT_ANGLE_EXIT else EXT_ANGLE_ENTER
        val curlAngle = if (previous == FingerState.CURLED) CURL_ANGLE_EXIT else CURL_ANGLE_ENTER
        val curlTip = if (previous == FingerState.CURLED) CURL_TIP_EXIT else CURL_TIP_ENTER

        val state = when {
            angle >= extAngle && tipWrist > pipWrist * 1.08f -> FingerState.EXTENDED
            angle <= curlAngle && tipToMcp <= curlTip -> FingerState.CURLED
            else -> FingerState.HALF
        }
        fingerMemory[slot] = state
        return state
    }

    private fun dist2(a: LandmarkPoint, b: LandmarkPoint): Float = hypot(a.x - b.x, a.y - b.y)

    private fun dist3(a: LandmarkPoint, b: LandmarkPoint): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun angle3(a: LandmarkPoint, b: LandmarkPoint, c: LandmarkPoint): Float {
        val bax = a.x - b.x
        val bay = a.y - b.y
        val baz = a.z - b.z
        val bcx = c.x - b.x
        val bcy = c.y - b.y
        val bcz = c.z - b.z
        val magBA = sqrt(bax * bax + bay * bay + baz * baz)
        val magBC = sqrt(bcx * bcx + bcy * bcy + bcz * bcz)
        if (magBA < 1e-6f || magBC < 1e-6f) return 0f
        val cosTheta = ((bax * bcx + bay * bcy + baz * bcz) / (magBA * magBC)).coerceIn(-1f, 1f)
        return Math.toDegrees(acos(cosTheta.toDouble())).toFloat()
    }

    private companion object {
        const val DEFAULT_DENSITY = 2.75f
        const val MIN_PALM_SCALE = 0.02f

        // Pose debounce
        const val ENTER_FRAMES = 2
        const val EXIT_FRAMES_STICKY = 3
        val STICKY_POSES = setOf(
            HandPose.PINCH,
            HandPose.CLOSED_FIST,
            HandPose.TWO_FINGERS_UP,
            HandPose.TWO_FINGERS_DOWN,
            HandPose.THREE_FINGERS,
        )

        // Finger posture thresholds (degrees at the PIP joint / tip distance in palm lengths)
        const val EXT_ANGLE_ENTER = 145f
        const val EXT_ANGLE_EXIT = 128f
        const val CURL_ANGLE_ENTER = 90f
        const val CURL_ANGLE_EXIT = 105f
        const val CURL_TIP_ENTER = 0.60f
        const val CURL_TIP_EXIT = 0.68f

        // Pinch (thumb-index)
        const val PINCH_APART_RATIO = 0.62f
        const val PINCH_APART_WINDOW_MS = 500L
        const val PINCH_ENGAGE_MAX_RATIO = 0.40f
        const val PINCH_FAST_ENGAGE_RATIO = 0.30f
        const val PINCH_RELEASE_RATIO = 0.52f
        const val NEAR_PINCH_RATIO = 0.50f
        const val MIN_TAP_MS = 30L
        const val MIDDLE_PINCH_RATIO = 0.30f
        const val MIDDLE_PINCH_HOLD_MS = 70L

        // Cursor pipeline
        const val ANCHOR_REWIND_MS = 90L
        const val POS_HISTORY_MS = 500L
        const val OFFSET_DECAY_TAU_SEC = 0.35f
        const val DWELL_RADIUS_DP = 14f

        // Hand loss
        const val HAND_LOST_GRACE_MS = 280L
        const val FILTER_RESET_AFTER_MS = 600L

        // Grab
        const val FIST_ARM_WINDOW_MS = 1800L
        const val FIST_GRAB_HOLD_MS = 260L

        // Swipe / scroll
        const val SWIPE_WINDOW_MS = 260L
        const val SWIPE_MIN_DX = 0.085f
        const val SWIPE_MIN_SPEED = 0.45f
        const val SWIPE_COOLDOWN_MS = 380L
        const val SCROLL_MIN_DY = 0.022f
        const val SCROLL_INTERVAL_MS = 130L

        // Palm flicks
        const val PALM_ARM_MS = 120L
    }
}
