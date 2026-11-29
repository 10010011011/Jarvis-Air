package com.example.data

import com.example.model.CursorMode
import com.example.model.HudCursorState
import com.example.model.ServiceRuntimeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-process command bridge allowing the foreground hand-tracking engine and voice controller
 * to dispatch zero-latency system actions to [com.example.service.JarvisAccessibilityService].
 */
interface AccessibilityActionExecutor {
    fun performTap(x: Float, y: Float)
    fun performLongPress(x: Float, y: Float)
    fun startDrag(x: Float, y: Float)
    fun moveDrag(x: Float, y: Float)
    fun endDrag(x: Float, y: Float)
    fun performScroll(startX: Float, startY: Float, dx: Float, dy: Float)
    fun performHome()
    fun performBack()
    fun performSwitchRecentApp(direction: Int)

    /**
     * Open Palm flick up. Opens the app switcher; when the switcher is already showing it closes
     * only the centered app card (all other background apps stay alive).
     */
    fun performAppSwitcherFlick()
    fun performScreenshot()
    fun adjustMediaVolume(direction: Int)
    fun runClearBackgroundMacro()
    fun triggerHapticPulse(heavy: Boolean = false)
}

object TrackingStateBus {

    private val _hudState = MutableStateFlow(HudCursorState())
    val hudState: StateFlow<HudCursorState> = _hudState.asStateFlow()

    private val _runtimeState = MutableStateFlow(ServiceRuntimeState())
    val runtimeState: StateFlow<ServiceRuntimeState> = _runtimeState.asStateFlow()

    @Volatile
    var accessibilityExecutor: AccessibilityActionExecutor? = null
        private set

    fun attachAccessibilityExecutor(executor: AccessibilityActionExecutor) {
        accessibilityExecutor = executor
        _runtimeState.update { it.copy(isAccessibilityConnected = true) }
    }

    fun detachAccessibilityExecutor(executor: AccessibilityActionExecutor) {
        if (accessibilityExecutor === executor) {
            accessibilityExecutor = null
            _runtimeState.update { it.copy(isAccessibilityConnected = false) }
        }
    }

    fun updateHud(transform: (HudCursorState) -> HudCursorState) {
        _hudState.update(transform)
    }

    fun hideHud() {
        _hudState.value = HudCursorState(mode = CursorMode.HIDDEN, isVisible = false)
    }

    fun emitCursorPulse() {
        _hudState.update { it.copy(pulseSequence = it.pulseSequence + 1L) }
    }

    fun updateRuntime(transform: (ServiceRuntimeState) -> ServiceRuntimeState) {
        _runtimeState.update(transform)
    }
}
