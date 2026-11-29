package com.example.model

enum class GestureType(
    val displayName: String,
    val gestureCue: String,
    val actionSummary: String,
    val isExtraPractical: Boolean = false,
) {
    INDEX_POINT("Air Mouse", "Index Finger Point", "Move HUD cursor (landmark 8)"),
    QUICK_PINCH(
        "Tap / Click",
        "Quick Pinch (Thumb + Index)",
        "Open your fingers, then snap thumb + index together to click where you aimed",
    ),
    PINCH_LONG_PRESS(
        "Long Press",
        "Pinch & Hold (0.45s)",
        "Context menu & text selection",
        isExtraPractical = true,
    ),
    CLOSED_FIST_DRAG(
        "Drag & Drop",
        "Open Hand, then Tight Fist (Hold & Move)",
        "Grab item; open hand to drop. A loose or resting fist never grabs",
    ),
    TWO_FINGER_SCROLL(
        "Swipe & Scroll",
        "Two Fingers Up = Swipe, Two Fingers Down = Scroll",
        "Fingers up: flick left/right to swipe pages. Fingers down: move hand up/down to scroll",
    ),
    THREE_FINGER_VOLUME("Volume Control", "Three Fingers + Slide Up/Down", "Adjust media volume with system UI"),
    PALM_PUSH_HOME("Minimize (Home)", "Open Palm + Quick Down Push", "Return immediately to Home screen"),
    PALM_SWIPE_RECENTS(
        "App Switcher",
        "Open Palm + Flick Left / Right / Up",
        "Flick left/right switches apps. Flick up opens the app switcher; flick up again inside it closes only the centered app",
    ),
    THUMB_FLICK_BACK(
        "System Back",
        "Thumb + Middle Fingertip Touch",
        "Touch thumb to middle fingertip with index, ring and pinky up (a thumb flick left also works)",
        isExtraPractical = true,
    ),
    OK_SCREENSHOT("Screenshot", "OK Sign (Hold 0.5s)", "Capture device screenshot"),
    SHAKA_VOICE("Voice Listener", "Shaka / Call Me (Hold 0.3s)", "Trigger Jarvis, Open App, or Clear Background"),
    PALM_CLUTCH("Pause / Wake Clutch", "Open Palm (Hold Still 1.5s)", "Freeze or resume gesture tracking"),
}

enum class CursorMode {
    HIDDEN,
    HOVER,
    DRAG,
    SCROLL,
    VOICE,
    PAUSED,
}

data class LandmarkPoint(
    val x: Float,
    val y: Float,
    val z: Float = 0f,
)

data class HudCursorState(
    val screenX: Float = 0f,
    val screenY: Float = 0f,
    val mode: CursorMode = CursorMode.HIDDEN,
    val holdProgress: Float = 0f,
    val pulseSequence: Long = 0L,
    val isVisible: Boolean = false,
)

/**
 * Runtime tuning knobs.
 *
 * Units note: the One Euro filter now runs on cursor coordinates normalised to the screen (0..1), so
 * [oneEuroBeta] is in "screens per second" units. The old pixel-space defaults (beta 0.55) made the
 * filter a near no-op, which is why the cursor shook.
 */
data class TrackingSettings(
    val innerBoxInsetX: Float = 0.22f,
    val innerBoxInsetY: Float = 0.20f,
    val oneEuroMinCutoff: Float = 0.9f,
    val oneEuroBeta: Float = 12f,
    val stickyRadiusDp: Float = 6f,
    val closeRangePadding: Float = 0.25f,
    val batterySaver: Boolean = true,
    val dwellClickMs: Long = 0L,
    val pinchLongPressMs: Long = 450L,
    val okHoldMs: Long = 500L,
    val shakaHoldMs: Long = 300L,
    val clutchHoldMs: Long = 1500L,
    val gestureCooldownMs: Long = 550L,
    val hapticsEnabled: Boolean = true,
    val enabledGestures: Set<GestureType> = GestureType.entries.toSet(),
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val customAliases: List<String> = emptyList(),
)

data class VoiceMatchResult(
    val app: InstalledAppInfo,
    val matchedTerm: String,
    val score: Float,
    val matchedViaAlias: Boolean,
)

sealed interface ModelDownloadState {
    data object Checking : ModelDownloadState
    data class Ready(val sourceLabel: String) : ModelDownloadState
    data object Missing : ModelDownloadState
    data class Downloading(val progress: Float) : ModelDownloadState
    data class Error(val message: String) : ModelDownloadState
}

data class ServiceRuntimeState(
    val isTrackingActive: Boolean = false,
    val isAccessibilityConnected: Boolean = false,
    val isPausedByClutch: Boolean = false,
    val isVoiceListening: Boolean = false,
    val fps: Int = 0,
    val activeGestureLabel: String = "Standby",
    val lastVoiceTranscript: String = "",
    val lastVoiceAction: String = "",
    val statusError: String? = null,
)
