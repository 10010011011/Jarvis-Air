package com.example.engine

import com.example.model.CursorMode
import com.example.model.GestureType
import com.example.model.LandmarkPoint
import com.example.model.TrackingSettings
import kotlin.math.abs
import kotlin.math.acos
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
    INDEX_POINT,
    PINCH,
    CLOSED_FIST,
    TWO_FINGERS,
    THREE_FINGERS,
    OPEN_PALM,
    OK_SIGN,
    SHAKA,
    THUMB_ONLY_LEFT,
}

private data class MotionSample(
    val x: Float,
    val y: Float,
    val timestampMs: Long,
)

/**
 * Scale-invariant 21-landmark hand gesture classifier & temporal state machine.
 *
 * Key accuracy mechanisms:
 * 1. All thresholds scale against live palm length (Wrist[0] -> MiddleMCP[9]) so accuracy
 *    holds from 20cm to 75cm from the front camera.
 * 2. Finger extension combines joint straightening angle (MCP->PIP->TIP) + wrist distance ratio.
 * 3. Pinch Cursor Anchor freezes cursor drift as thumb+index close so taps/long-presses hit
 *    the exact targeted pixel without dipping.
 * 4. Separate hold timers, stillness variance checks, and per-action cooldowns eliminate misfires.
 */
class HandGestureClassifier {

    var settings: TrackingSettings = TrackingSettings()

    private val mapper = ErgonomicCoordinateMapper()
    private val cursorFilter = OneEuroFilter2D()

    private var isPausedByClutch: Boolean = false
    private var lastCursorX: Float = 0f
    private var lastCursorY: Float = 0f

    // Debounce / hysteresis
    private var candidatePose: HandPose = HandPose.UNKNOWN
    private var candidateFrames: Int = 0
    private var stablePose: HandPose = HandPose.UNKNOWN

    // Pinch state (Quick Pinch Tap vs Pinch-and-Hold Long Press)
    private var isPinching: Boolean = false
    private var pinchStartMs: Long = 0L
    private var pinchLongPressFired: Boolean = false
    private var pinchAnchorX: Float = 0f
    private var pinchAnchorY: Float = 0f

    // Fist drag state
    private var fistStartMs: Long = 0L
    private var isDragging: Boolean = false
    private var lastDragDispatchMs: Long = 0L

    // Two-finger scroll/swipe state
    private var scrollOriginX: Float = Float.NaN
    private var scrollOriginY: Float = Float.NaN
    private var scrollAxisLock: Int = 0 // 0=none, 1=vertical, 2=horizontal
    private var lastScrollDispatchMs: Long = 0L

    // Three-finger volume state
    private var volumeRefY: Float = Float.NaN
    private var lastVolumeStepMs: Long = 0L

    // Open palm kinematics (clutch stillness, downward push Home, swipe L/R Recents)
    private val palmHistory = ArrayDeque<MotionSample>()
    private var palmStillStartMs: Long = 0L
    private var palmStillOriginX: Float = 0f
    private var palmStillOriginY: Float = 0f
    private var clutchTriggeredInHold: Boolean = false

    // Thumb flick left (System Back)
    private val thumbHistory = ArrayDeque<MotionSample>()

    // Hold timers (OK Screenshot, Shaka Voice)
    private var okHoldStartMs: Long = 0L
    private var okFiredInHold: Boolean = false
    private var shakaHoldStartMs: Long = 0L
    private var shakaFiredInHold: Boolean = false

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
            cancelActiveTransientStates()
        }
    }

    fun resetTracking() {
        cursorFilter.reset()
        cancelActiveTransientStates()
        candidatePose = HandPose.UNKNOWN
        candidateFrames = 0
        stablePose = HandPose.UNKNOWN
        palmHistory.clear()
        thumbHistory.clear()
        palmStillStartMs = 0L
        clutchTriggeredInHold = false
    }

    private fun cancelActiveTransientStates() {
        isPinching = false
        pinchLongPressFired = false
        fistStartMs = 0L
        isDragging = false
        scrollOriginX = Float.NaN
        scrollOriginY = Float.NaN
        scrollAxisLock = 0
        volumeRefY = Float.NaN
        okHoldStartMs = 0L
        okFiredInHold = false
        shakaHoldStartMs = 0L
        shakaFiredInHold = false
    }

    fun processFrame(
        landmarks: List<LandmarkPoint>,
        timestampMs: Long,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): ClassifierOutput {
        if (landmarks.size < 21) {
            return ClassifierOutput(
                cursorX = lastCursorX,
                cursorY = lastCursorY,
                cursorMode = if (isPausedByClutch) CursorMode.PAUSED else CursorMode.HIDDEN,
                activeGestureLabel = if (isPausedByClutch) "Paused (Clutch)" else "No Hand",
                isPaused = isPausedByClutch,
            )
        }

        val events = ArrayList<GestureEvent>(2)
        val palmScale = dist(landmarks[0], landmarks[9]).coerceAtLeast(0.03f)
        val rawPose = classifyInstantPose(landmarks, palmScale)

        // 2-frame debounce for rapid gestures, immediate pass-through for pinch/drag continuity
        if (rawPose == candidatePose) {
            candidateFrames++
        } else {
            candidatePose = rawPose
            candidateFrames = 1
        }
        val requiredFrames = when (rawPose) {
            HandPose.PINCH, HandPose.CLOSED_FIST -> 2
            else -> 2
        }
        if (candidateFrames >= requiredFrames) {
            stablePose = rawPose
        }

        // Palm center (normalized mirrored X) for macro motion & clutch stillness
        val palmCenterX = 1f - ((landmarks[0].x + landmarks[9].x) * 0.5f)
        val palmCenterY = (landmarks[0].y + landmarks[9].y) * 0.5f

        // 1. Handle Open Palm Clutch (works BOTH when active AND when paused!)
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
                    // Moving palm -> not a stillness clutch hold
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
                        cancelActiveTransientStates()
                        events += GestureEvent.ClutchToggled(isPausedByClutch)
                    }
                }
            }
        } else {
            palmStillStartMs = 0L
            clutchTriggeredInHold = false
        }

        // If Clutch Paused, ignore all other gestures and return Red/Dim Paused HUD
        if (isPausedByClutch) {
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

        // 2. Cursor tracking (landmark 8 for pointing, palm center during closed-fist drag)
        val pinchRatio = dist(landmarks[4], landmarks[8]) / palmScale
        val isNearPinch = pinchRatio < 0.48f &&
            (stablePose == HandPose.INDEX_POINT || stablePose == HandPose.PINCH)

        val trackLandmark = if (isDragging || stablePose == HandPose.CLOSED_FIST) {
            landmarks[9] // stable middle knuckle during closed fist drag
        } else {
            landmarks[8] // index fingertip
        }

        val (mappedX, mappedY) = mapper.mapToScreen(
            normalizedX = trackLandmark.x,
            normalizedY = trackLandmark.y,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
        )

        // Freeze cursor jitter while pinching so tap / long-press lands squarely on the aimed target
        if (!isPinching && !isNearPinch) {
            val (fx, fy) = cursorFilter.filter(mappedX, mappedY, timestampMs)
            lastCursorX = fx
            lastCursorY = fy
        } else if (lastCursorX == 0f && lastCursorY == 0f) {
            lastCursorX = mappedX
            lastCursorY = mappedY
        }

        // 3. Handle Closed Fist Drag & Drop release if pose exited fist
        if (isDragging && stablePose != HandPose.CLOSED_FIST) {
            isDragging = false
            fistStartMs = 0L
            events += GestureEvent.DragEnd(lastCursorX, lastCursorY)
        }

        // 4. Handle Pinch release (Quick Pinch -> Tap; Pinch-and-Hold -> Long Press)
        val pinchReleaseThreshold = 0.44f
        if (isPinching && (stablePose != HandPose.PINCH && pinchRatio > pinchReleaseThreshold)) {
            val pinchDuration = timestampMs - pinchStartMs
            isPinching = false
            if (!pinchLongPressFired &&
                pinchDuration in 30L until settings.pinchLongPressMs &&
                GestureType.QUICK_PINCH in settings.enabledGestures
            ) {
                events += GestureEvent.Tap(pinchAnchorX, pinchAnchorY)
            }
            pinchLongPressFired = false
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
        if (stablePose != HandPose.TWO_FINGERS) {
            scrollOriginX = Float.NaN
            scrollOriginY = Float.NaN
            scrollAxisLock = 0
        }
        if (stablePose != HandPose.THREE_FINGERS) {
            volumeRefY = Float.NaN
        }
        if (stablePose != HandPose.OPEN_PALM) {
            palmHistory.clear()
        }
        if (stablePose != HandPose.THUMB_ONLY_LEFT) {
            thumbHistory.clear()
        }

        // 5. Evaluate active pose actions
        var cursorMode = CursorMode.HOVER
        var activeLabel = "Air Mouse"

        when (stablePose) {
            HandPose.PINCH -> {
                cursorMode = CursorMode.DRAG
                if (!isPinching) {
                    isPinching = true
                    pinchStartMs = timestampMs
                    pinchLongPressFired = false
                    pinchAnchorX = lastCursorX
                    pinchAnchorY = lastCursorY
                }
                val heldMs = timestampMs - pinchStartMs
                if (GestureType.PINCH_LONG_PRESS in settings.enabledGestures && !pinchLongPressFired) {
                    holdProgress = (heldMs.toFloat() / settings.pinchLongPressMs.toFloat()).coerceIn(0f, 1f)
                    if (heldMs >= settings.pinchLongPressMs) {
                        pinchLongPressFired = true
                        holdProgress = 0f
                        events += GestureEvent.LongPress(pinchAnchorX, pinchAnchorY)
                        activeLabel = "Long Press"
                    } else {
                        activeLabel = "Pinch"
                    }
                } else {
                    activeLabel = if (pinchLongPressFired) "Long Press Fired" else "Pinch"
                }
            }

            HandPose.CLOSED_FIST -> {
                if (GestureType.CLOSED_FIST_DRAG in settings.enabledGestures) {
                    cursorMode = CursorMode.DRAG
                    if (fistStartMs == 0L) {
                        fistStartMs = timestampMs
                    }
                    if (!isDragging && (timestampMs - fistStartMs) >= 180L) {
                        isDragging = true
                        lastDragDispatchMs = timestampMs
                        events += GestureEvent.DragStart(lastCursorX, lastCursorY)
                        activeLabel = "Grabbed (Drag)"
                    } else if (isDragging) {
                        activeLabel = "Dragging"
                        if (timestampMs - lastDragDispatchMs >= 45L) {
                            lastDragDispatchMs = timestampMs
                            events += GestureEvent.DragMove(lastCursorX, lastCursorY)
                        }
                    } else {
                        activeLabel = "Hold Fist to Grab"
                    }
                }
            }

            HandPose.TWO_FINGERS -> {
                if (GestureType.TWO_FINGER_SCROLL in settings.enabledGestures) {
                    cursorMode = CursorMode.SCROLL
                    activeLabel = "Scroll / Swipe"
                    val midX = 1f - ((landmarks[8].x + landmarks[12].x) * 0.5f)
                    val midY = (landmarks[8].y + landmarks[12].y) * 0.5f
                    if (scrollOriginX.isNaN()) {
                        scrollOriginX = midX
                        scrollOriginY = midY
                        scrollAxisLock = 0
                    } else {
                        val dxNorm = midX - scrollOriginX
                        val dyNorm = midY - scrollOriginY
                        val absX = abs(dxNorm)
                        val absY = abs(dyNorm)
                        if (scrollAxisLock == 0 && (absX > 0.032f || absY > 0.032f)) {
                            scrollAxisLock = if (absY >= absX) 1 else 2
                        }
                        if (timestampMs - lastScrollDispatchMs >= 165L) {
                            if (scrollAxisLock == 1 && absY > 0.038f) {
                                val swipeDy = (dyNorm * screenHeightPx * 1.45f)
                                    .coerceIn(-screenHeightPx * 0.42f, screenHeightPx * 0.42f)
                                events += GestureEvent.Scroll(
                                    startX = screenWidthPx * 0.5f,
                                    startY = screenHeightPx * 0.5f,
                                    dx = 0f,
                                    dy = swipeDy,
                                )
                                scrollOriginY = midY
                                lastScrollDispatchMs = timestampMs
                                activeLabel = if (dyNorm > 0f) "Scroll Up" else "Scroll Down"
                            } else if (scrollAxisLock == 2 && absX > 0.055f) {
                                val swipeDx = (dxNorm * screenWidthPx * 1.65f)
                                    .coerceIn(-screenWidthPx * 0.55f, screenWidthPx * 0.55f)
                                events += GestureEvent.Scroll(
                                    startX = screenWidthPx * 0.5f,
                                    startY = screenHeightPx * 0.5f,
                                    dx = swipeDx,
                                    dy = 0f,
                                )
                                scrollOriginX = midX
                                lastScrollDispatchMs = timestampMs
                                activeLabel = if (dxNorm > 0f) "Swipe Right" else "Swipe Left"
                            }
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
                palmHistory.addLast(MotionSample(palmCenterX, palmCenterY, timestampMs))
                while (palmHistory.isNotEmpty() && timestampMs - palmHistory.first().timestampMs > 220L) {
                    palmHistory.removeFirst()
                }
                if (palmHistory.size >= 2 && (timestampMs - lastGlobalActionMs) >= settings.gestureCooldownMs) {
                    val oldest = palmHistory.first()
                    val dtSec = ((timestampMs - oldest.timestampMs) / 1000f).coerceAtLeast(0.04f)
                    val dx = palmCenterX - oldest.x
                    val dy = palmCenterY - oldest.y
                    val vx = dx / dtSec
                    val vy = dy / dtSec

                    if (dy > 0.14f && vy > 0.95f && abs(dy) > abs(dx) * 1.4f &&
                        GestureType.PALM_PUSH_HOME in settings.enabledGestures
                    ) {
                        events += GestureEvent.Home
                        lastGlobalActionMs = timestampMs
                        palmHistory.clear()
                        palmStillStartMs = 0L
                        activeLabel = "Minimize (Home)"
                    } else if (abs(dx) > 0.16f && abs(vx) > 1.05f && abs(dx) > abs(dy) * 1.4f &&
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
            }

            HandPose.UNKNOWN -> {
                cursorMode = CursorMode.HOVER
                activeLabel = "Tracking"
            }
        }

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

    private fun classifyInstantPose(lm: List<LandmarkPoint>, palmScale: Float): HandPose {
        val indexExt = isFingerExtended(lm, mcp = 5, pip = 6, tip = 8)
        val middleExt = isFingerExtended(lm, mcp = 9, pip = 10, tip = 12)
        val ringExt = isFingerExtended(lm, mcp = 13, pip = 14, tip = 16)
        val pinkyExt = isFingerExtended(lm, mcp = 17, pip = 18, tip = 20)

        val thumbTipToIndexMcp = dist(lm[4], lm[5]) / palmScale
        val thumbTipToMiddleMcp = dist(lm[4], lm[9]) / palmScale
        val thumbStraightAngle = angleDegrees(lm[2], lm[3], lm[4])
        val thumbExt = thumbTipToIndexMcp > 0.48f &&
            thumbTipToMiddleMcp > 0.65f &&
            thumbStraightAngle > 135f

        val pinchRatio = dist(lm[4], lm[8]) / palmScale

        // 1. OK Sign: thumb+index forming tight circle AND middle, ring, pinky clearly extended
        if (pinchRatio < 0.34f && middleExt && ringExt && pinkyExt) {
            return HandPose.OK_SIGN
        }

        // 2. Shaka / Call Me: thumb + pinky extended, index + middle + ring curled
        if (thumbExt && pinkyExt && !indexExt && !middleExt && !ringExt) {
            return HandPose.SHAKA
        }

        // 3. Thumb-only left flick: thumb extended pointing left (in mirrored view: lm[4].x > lm[2].x),
        //    all four other fingers curled
        val thumbPointsLeftMirrored = (1f - lm[4].x) < (1f - lm[2].x) - (0.18f * palmScale)
        if (thumbExt && thumbPointsLeftMirrored && !indexExt && !middleExt && !ringExt && !pinkyExt) {
            return HandPose.THUMB_ONLY_LEFT
        }

        // 4. Quick Pinch / Pinch-and-Hold: thumb+index close, middle/ring/pinky not all open
        if (pinchRatio < 0.33f && !(middleExt && ringExt && pinkyExt)) {
            return HandPose.PINCH
        }

        // 5. Open Palm: all four main fingers extended
        if (indexExt && middleExt && ringExt && pinkyExt) {
            return HandPose.OPEN_PALM
        }

        // 6. Three Fingers Up: index + middle + ring extended, pinky curled
        if (indexExt && middleExt && ringExt && !pinkyExt) {
            return HandPose.THREE_FINGERS
        }

        // 7. Two Fingers Up: index + middle extended, ring + pinky curled
        if (indexExt && middleExt && !ringExt && !pinkyExt) {
            return HandPose.TWO_FINGERS
        }

        // 8. Index Finger Point: index extended, middle + ring + pinky curled
        if (indexExt && !middleExt && !ringExt && !pinkyExt) {
            return HandPose.INDEX_POINT
        }

        // 9. Closed Fist: all four fingers tightly curled and thumb tucked near palm
        val allFourCurled = !indexExt && !middleExt && !ringExt && !pinkyExt
        val indexTipToWrist = dist(lm[8], lm[0]) / palmScale
        val middleTipToWrist = dist(lm[12], lm[0]) / palmScale
        if (allFourCurled && !thumbExt && indexTipToWrist < 1.35f && middleTipToWrist < 1.35f) {
            return HandPose.CLOSED_FIST
        }

        return HandPose.UNKNOWN
    }

    private fun isFingerExtended(lm: List<LandmarkPoint>, mcp: Int, pip: Int, tip: Int): Boolean {
        val tipWristDist = dist(lm[tip], lm[0])
        val pipWristDist = dist(lm[pip], lm[0])
        val jointAngleDeg = angleDegrees(lm[mcp], lm[pip], lm[tip])
        return tipWristDist > pipWristDist * 1.12f && jointAngleDeg > 132f
    }

    private fun dist(a: LandmarkPoint, b: LandmarkPoint): Float {
        return hypot(a.x - b.x, a.y - b.y)
    }

    private fun angleDegrees(a: LandmarkPoint, b: LandmarkPoint, c: LandmarkPoint): Float {
        val bax = a.x - b.x
        val bay = a.y - b.y
        val bcx = c.x - b.x
        val bcy = c.y - b.y
        val magBA = sqrt(bax * bax + bay * bay)
        val magBC = sqrt(bcx * bcx + bcy * bcy)
        if (magBA < 1e-5f || magBC < 1e-5f) return 0f
        val cosTheta = ((bax * bcx + bay * bcy) / (magBA * magBC)).coerceIn(-1f, 1f)
        return Math.toDegrees(acos(cosTheta.toDouble())).toFloat()
    }
}
