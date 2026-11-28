package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.example.data.SettingsRepository
import com.example.data.TrackingStateBus
import com.example.model.CursorMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Handles Shaka-triggered voice commands via Android SpeechRecognizer:
 * 1. "Jarvis" -> Immediately stops & destroys SpeechRecognizer, waits 200ms for mic handoff,
 *    then launches Intent(Intent.ACTION_VOICE_COMMAND) to open Gemini directly in listening mode.
 * 2. "Open [App Name]" -> Fuzzy-matches custom aliases + installed launchable apps and launches.
 * 3. "Clear background" -> Triggers Accessibility macro to clear recents and relaunch active app.
 */
class VoiceCommandController(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val serviceScope: CoroutineScope,
    private val onStateChanged: (isListening: Boolean) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening: Boolean = false
    private var commandHandled: Boolean = false

    fun startListening() {
        mainHandler.post {
            if (isListening) return@post
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                TrackingStateBus.updateRuntime {
                    it.copy(
                        lastVoiceAction = "Speech recognition unavailable on device",
                        isVoiceListening = false,
                    )
                }
                return@post
            }

            destroyRecognizerImmediate()
            commandHandled = false
            isListening = true
            onStateChanged(true)
            TrackingStateBus.updateRuntime {
                it.copy(
                    isVoiceListening = true,
                    activeGestureLabel = "Voice Listening...",
                    lastVoiceTranscript = "",
                )
            }
            TrackingStateBus.updateHud { it.copy(mode = CursorMode.VOICE, holdProgress = 0f) }

            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit

                override fun onError(error: Int) {
                    if (!commandHandled) {
                        finishListening("Voice timed out (code $error)")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (commandHandled) return
                    val matches = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        .orEmpty()
                    val best = matches.firstOrNull().orEmpty()
                    if (best.isNotBlank()) {
                        TrackingStateBus.updateRuntime { it.copy(lastVoiceTranscript = best) }
                        // Fast-path "Jarvis" handoff on partial speech for minimal latency
                        if (isJarvisWakeCommand(best)) {
                            commandHandled = true
                            executeJarvisHandoff(best)
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (commandHandled) return
                    val matches = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        .orEmpty()
                    if (matches.isEmpty()) {
                        finishListening("No speech detected")
                        return
                    }
                    commandHandled = true
                    handleRecognizedTranscripts(matches)
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }
            runCatching {
                recognizer.startListening(intent)
            }.onFailure { err ->
                finishListening("Mic error: ${err.localizedMessage ?: "failed"}")
            }
        }
    }

    fun stopAndRelease() {
        mainHandler.post {
            destroyRecognizerImmediate()
            if (isListening) {
                isListening = false
                onStateChanged(false)
                TrackingStateBus.updateRuntime { it.copy(isVoiceListening = false) }
            }
        }
    }

    private fun handleRecognizedTranscripts(candidates: List<String>) {
        val primary = candidates.first()
        TrackingStateBus.updateRuntime { it.copy(lastVoiceTranscript = primary) }

        // 1. Check "Jarvis" command -> hand off microphone to Gemini
        if (candidates.any { isJarvisWakeCommand(it) }) {
            executeJarvisHandoff(primary)
            return
        }

        // 2. Check "Clear background" macro
        if (candidates.any { isClearBackgroundCommand(it) }) {
            finishListening("Running Clear Background macro")
            TrackingStateBus.accessibilityExecutor?.runClearBackgroundMacro()
            return
        }

        // 3. Check "Open [App Name]" with custom alias + fuzzy matching
        val openCandidate = candidates.firstNotNullOfOrNull { spoken ->
            VoiceAppMatcher.extractAppQuery(spoken)
        }
        if (openCandidate != null) {
            finishListening("Matching \"$openCandidate\"...")
            serviceScope.launch(Dispatchers.IO) {
                val aliases = settingsRepository.customAliasesFlow.first()
                val installed = settingsRepository.loadInstalledLaunchableApps(aliases)
                val match = VoiceAppMatcher.matchBestApp(openCandidate, installed)
                if (match != null) {
                    val launchIntent = context.packageManager
                        .getLaunchIntentForPackage(match.app.packageName)
                        ?.apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                        }
                    if (launchIntent != null) {
                        context.startActivity(launchIntent)
                        TrackingStateBus.emitCursorPulse()
                        TrackingStateBus.accessibilityExecutor?.triggerHapticPulse(heavy = false)
                        TrackingStateBus.updateRuntime {
                            val pct = (match.score * 100).toInt()
                            it.copy(lastVoiceAction = "Opened ${match.app.label} ($pct%)")
                        }
                    } else {
                        TrackingStateBus.updateRuntime {
                            it.copy(lastVoiceAction = "Cannot launch ${match.app.label}")
                        }
                    }
                } else {
                    TrackingStateBus.updateRuntime {
                        it.copy(lastVoiceAction = "No app matched \"$openCandidate\"")
                    }
                }
            }
            return
        }

        finishListening("Unrecognized: \"$primary\"")
    }

    private fun executeJarvisHandoff(transcript: String) {
        // Immediately stop, cancel, and destroy SpeechRecognizer on main thread to release audio focus
        destroyRecognizerImmediate()
        isListening = false
        onStateChanged(false)
        TrackingStateBus.updateRuntime {
            it.copy(
                isVoiceListening = false,
                lastVoiceTranscript = transcript,
                lastVoiceAction = "Handing off mic to Gemini...",
            )
        }
        TrackingStateBus.updateHud { it.copy(mode = CursorMode.HOVER) }

        serviceScope.launch(Dispatchers.Main) {
            // Exact 200ms mic handoff window before firing ACTION_VOICE_COMMAND
            delay(200L)
            val voiceIntent = Intent(Intent.ACTION_VOICE_COMMAND).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(voiceIntent)
                TrackingStateBus.emitCursorPulse()
                TrackingStateBus.updateRuntime {
                    it.copy(lastVoiceAction = "Gemini Voice Command launched")
                }
            }.onFailure { err ->
                TrackingStateBus.updateRuntime {
                    it.copy(lastVoiceAction = "Voice assistant launch failed: ${err.localizedMessage}")
                }
            }
        }
    }

    private fun finishListening(actionMessage: String) {
        destroyRecognizerImmediate()
        isListening = false
        onStateChanged(false)
        TrackingStateBus.updateRuntime {
            it.copy(
                isVoiceListening = false,
                lastVoiceAction = actionMessage,
            )
        }
        TrackingStateBus.updateHud { state ->
            if (state.mode == CursorMode.VOICE) state.copy(mode = CursorMode.HOVER) else state
        }
    }

    private fun destroyRecognizerImmediate() {
        speechRecognizer?.let { sr ->
            runCatching { sr.stopListening() }
            runCatching { sr.cancel() }
            runCatching { sr.destroy() }
        }
        speechRecognizer = null
    }

    companion object {
        fun isJarvisWakeCommand(transcript: String): Boolean {
            val norm = VoiceAppMatcher.normalize(transcript)
            return norm == "jarvis" || norm == "hey jarvis" || norm.startsWith("jarvis ")
        }

        fun isClearBackgroundCommand(transcript: String): Boolean {
            val norm = VoiceAppMatcher.normalize(transcript)
            return norm.contains("clear background") ||
                norm.contains("clear all apps") ||
                norm.contains("clear recent") ||
                norm.contains("close background")
        }
    }
}
