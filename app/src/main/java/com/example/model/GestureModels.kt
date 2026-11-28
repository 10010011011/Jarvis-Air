package com.example.model

enum class GestureType(
    val displayName: String,
    val gestureCue: String,
    val actionSummary: String,
    val isExtraPractical: Boolean = false,
) {
    INDEX_POINT("Air Mouse", "Index Finger Point", "Move HUD cursor (landmark 8)"),
    QUICK_PINCH("Tap / Click", "Quick Pinch (Thumb + Index)", "Left click at stabilized anchor"),
    PINCH_LONG_PRESS(
        "Long Press",
        "Pinch & Hold (0.45s)",
        "Context menu & text selection",
        isExtraPractical = true,
    ),
    CLOSED_FIST_DRAG("Drag & Drop", "Closed Fist (Hold & Move)", "Grab item; open hand to drop"),
    TWO_FINGER_SCROLL("Scroll & Swipe", "Two Fingers Up + Move", "Scroll up/down & swipe pages left/right"),
    THREE_FINGER_VOLUME("Volume Control", "Three Fingers + Slide Up/Down", "Adjust media volume with system UI"),
    PALM_PUSH_HOME("Minimize (Home)", "Open Palm + Quick Down Push", "Return immediately to Home screen"),
    PALM_SWIPE_RECENTS("Switch Apps", "Open Palm + Quick Swipe L/R", "Switch between recent apps"),
    THUMB_FLICK_BACK(
        "System Back",
        "Thumb Flick Left",
        "Navigate back one screen",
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

data class TrackingSettings(
    val innerBoxInsetX: Float = 0.22f,
    val innerBoxInsetY: Float = 0.20f,
    val oneEuroMinCutoff: Float = 1.25f,
    val oneEuroBeta: Float = 0.55f,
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
