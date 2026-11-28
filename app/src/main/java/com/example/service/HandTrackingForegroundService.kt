package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.example.MainActivity
import com.example.R
import com.example.data.HandModelManager
import com.example.data.SettingsRepository
import com.example.data.TrackingStateBus
import com.example.engine.GestureEvent
import com.example.engine.HandGestureClassifier
import com.example.model.CursorMode
import com.example.model.LandmarkPoint
import com.example.voice.VoiceCommandController
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.RandomAccessFile
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service hosting the front-camera CameraX pipeline and MediaPipe HandLandmarker
 * in LIVE_STREAM mode (automatically dropping stale frames with zero lag buildup).
 */
class HandTrackingForegroundService : Service(), LifecycleOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var modelManager: HandModelManager
    private lateinit var voiceController: VoiceCommandController
    private val classifier = HandGestureClassifier()

    private var cameraExecutor: ExecutorService? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var handLandmarker: HandLandmarker? = null

    private val isProcessingFrame = AtomicBoolean(false)
    private val isVoiceListening = AtomicBoolean(false)
    private var isPausedManually: Boolean = false

    // Reused rotation matrix & bitmap pool to avoid GC spikes at 30+ FPS
    private val rotationMatrix = Matrix()
    private var fpsCounter = 0
    private var fpsWindowStartMs = 0L

    override fun onCreate() {
        super.onCreate()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        settingsRepository = SettingsRepository(applicationContext)
        modelManager = HandModelManager(applicationContext)
        voiceController = VoiceCommandController(
            context = applicationContext,
            settingsRepository = settingsRepository,
            serviceScope = serviceScope,
            onStateChanged = { listening ->
                isVoiceListening.set(listening)
                updateNotification()
            },
        )
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTrackingAndSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                isPausedManually = !isPausedManually
                classifier.setPausedManually(isPausedManually)
                TrackingStateBus.updateRuntime {
                    it.copy(
                        isPausedByClutch = isPausedManually,
                        activeGestureLabel = if (isPausedManually) "Paused (Clutch)" else "Air Mouse",
                    )
                }
                TrackingStateBus.updateHud {
                    it.copy(
                        mode = if (isPausedManually) CursorMode.PAUSED else CursorMode.HOVER,
                        holdProgress = 0f,
                    )
                }
                updateNotification()
                return START_STICKY
            }
            else -> {
                startForegroundSafe()
                if (lifecycleRegistry.currentState != Lifecycle.State.STARTED) {
                    lifecycleRegistry.currentState = Lifecycle.State.STARTED
                    startEngine()
                }
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopCameraAndLandmarker()
        voiceController.stopAndRelease()
        TrackingStateBus.hideHud()
        TrackingStateBus.updateRuntime {
            it.copy(
                isTrackingActive = false,
                isPausedByClutch = false,
                isVoiceListening = false,
                fps = 0,
                activeGestureLabel = "Standby",
            )
        }
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundSafe() {
        val notification = buildNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun startEngine() {
        serviceScope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                classifier.applySettings(settings)
            }
        }

        serviceScope.launch {
            TrackingStateBus.updateRuntime {
                it.copy(
                    isTrackingActive = true,
                    statusError = null,
                    activeGestureLabel = "Initializing Hand Tracker...",
                )
            }
            val resolved = modelManager.ensureModelAvailable()
            if (resolved == null) {
                TrackingStateBus.updateRuntime {
                    it.copy(
                        isTrackingActive = false,
                        statusError = "Hand tracking model unavailable. Tap Fetch Model with internet.",
                        activeGestureLabel = "Model Missing",
                    )
                }
                stopSelf()
                return@launch
            }

            val landmarker = createHandLandmarker(resolved)
            if (landmarker == null) {
                TrackingStateBus.updateRuntime {
                    it.copy(
                        isTrackingActive = false,
                        statusError = "Unable to initialize MediaPipe HandLandmarker.",
                        activeGestureLabel = "Init Failed",
                    )
                }
                stopSelf()
                return@launch
            }
            handLandmarker = landmarker
            startFrontCameraPipeline()
        }
    }

    private fun createHandLandmarker(model: HandModelManager.ResolvedModel): HandLandmarker? {
        // Prefer GPU delegate for ultra-fast inference, with seamless CPU fallback
        return tryBuildLandmarker(model, Delegate.GPU)
            ?: tryBuildLandmarker(model, Delegate.CPU)
    }

    private fun tryBuildLandmarker(
        model: HandModelManager.ResolvedModel,
        delegate: Delegate,
    ): HandLandmarker? {
        return runCatching {
            val baseBuilder = BaseOptions.builder().setDelegate(delegate)
            when (model) {
                is HandModelManager.ResolvedModel.BundledAsset -> {
                    baseBuilder.setModelAssetPath(model.assetName)
                }
                is HandModelManager.ResolvedModel.LocalFile -> {
                    val buffer: MappedByteBuffer = RandomAccessFile(model.file, "r").use { raf ->
                        raf.channel.map(FileChannel.MapMode.READ_ONLY, 0L, raf.channel.size())
                    }
                    baseBuilder.setModelAssetBuffer(buffer)
                }
            }
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseBuilder.build())
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.62f)
                .setMinHandPresenceConfidence(0.60f)
                .setMinTrackingConfidence(0.58f)
                .setResultListener { result, _ -> onLandmarkerResult(result) }
                .setErrorListener { error ->
                    TrackingStateBus.updateRuntime {
                        it.copy(statusError = error.localizedMessage)
                    }
                }
                .build()
            HandLandmarker.createFromOptions(applicationContext, options)
        }.getOrNull()
    }

    private fun startFrontCameraPipeline() {
        val executor = Executors.newSingleThreadExecutor()
        cameraExecutor = executor

        val providerFuture = ProcessCameraProvider.getInstance(applicationContext)
        providerFuture.addListener(
            {
                runCatching {
                    val provider = providerFuture.get()
                    cameraProvider = provider

                    val resolutionSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(480, 360),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build()

                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(resolutionSelector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()

                    analysis.setAnalyzer(executor) { imageProxy ->
                        analyzeCameraFrame(imageProxy)
                    }

                    val selector = if (provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }

                    provider.unbindAll()
                    provider.bindToLifecycle(this, selector, analysis)
                    TrackingStateBus.updateRuntime {
                        it.copy(
                            isTrackingActive = true,
                            activeGestureLabel = "Air Mouse Ready",
                        )
                    }
                }.onFailure { err ->
                    TrackingStateBus.updateRuntime {
                        it.copy(
                            isTrackingActive = false,
                            statusError = "Front camera unavailable: ${err.localizedMessage}",
                        )
                    }
                    stopSelf()
                }
            },
            ContextCompat.getMainExecutor(applicationContext),
        )
    }

    private fun analyzeCameraFrame(imageProxy: ImageProxy) {
        val landmarker = handLandmarker
        if (landmarker == null || !isProcessingFrame.compareAndSet(false, true)) {
            imageProxy.close()
            return
        }
        try {
            val rawBitmap = Bitmap.createBitmap(
                imageProxy.width,
                imageProxy.height,
                Bitmap.Config.ARGB_8888,
            )
            imageProxy.planes[0].buffer.rewind()
            rawBitmap.copyPixelsFromBuffer(imageProxy.planes[0].buffer)

            val rotation = imageProxy.imageInfo.rotationDegrees
            val uprightBitmap = if (rotation != 0) {
                rotationMatrix.reset()
                rotationMatrix.postRotate(rotation.toFloat())
                val rotated = Bitmap.createBitmap(
                    rawBitmap,
                    0,
                    0,
                    rawBitmap.width,
                    rawBitmap.height,
                    rotationMatrix,
                    false,
                )
                rawBitmap.recycle()
                rotated
            } else {
                rawBitmap
            }

            val mpImage = BitmapImageBuilder(uprightBitmap).build()
            landmarker.detectAsync(mpImage, SystemClock.uptimeMillis())
        } catch (_: Throwable) {
            isProcessingFrame.set(false)
        } finally {
            imageProxy.close()
        }
    }

    private fun onLandmarkerResult(result: HandLandmarkerResult) {
        isProcessingFrame.set(false)

        val now = SystemClock.uptimeMillis()
        fpsCounter++
        if (fpsWindowStartMs == 0L) {
            fpsWindowStartMs = now
        } else if (now - fpsWindowStartMs >= 1000L) {
            val measuredFps = fpsCounter
            fpsCounter = 0
            fpsWindowStartMs = now
            TrackingStateBus.updateRuntime { it.copy(fps = measuredFps) }
        }

        // Pause gesture dispatch while Shaka voice listener holds the mic
        if (isVoiceListening.get()) {
            return
        }

        val hand = result.landmarks().firstOrNull()
        if (hand.isNullOrEmpty()) {
            val paused = TrackingStateBus.runtimeState.value.isPausedByClutch
            if (!paused) {
                TrackingStateBus.updateHud { it.copy(isVisible = false, holdProgress = 0f) }
            }
            return
        }

        val points = hand.map { LandmarkPoint(it.x(), it.y(), it.z()) }
        val dm = resources.displayMetrics
        val output = classifier.processFrame(
            landmarks = points,
            timestampMs = now,
            screenWidthPx = dm.widthPixels,
            screenHeightPx = dm.heightPixels,
        )

        TrackingStateBus.updateHud { prev ->
            prev.copy(
                screenX = output.cursorX,
                screenY = output.cursorY,
                mode = output.cursorMode,
                holdProgress = output.holdProgress,
                isVisible = output.cursorMode != CursorMode.HIDDEN,
            )
        }

        TrackingStateBus.updateRuntime { prev ->
            if (prev.activeGestureLabel != output.activeGestureLabel || prev.isPausedByClutch != output.isPaused) {
                prev.copy(
                    activeGestureLabel = output.activeGestureLabel,
                    isPausedByClutch = output.isPaused,
                )
            } else {
                prev
            }
        }

        val executor = TrackingStateBus.accessibilityExecutor
        for (event in output.events) {
            when (event) {
                is GestureEvent.Tap -> executor?.performTap(event.x, event.y)
                is GestureEvent.LongPress -> executor?.performLongPress(event.x, event.y)
                is GestureEvent.DragStart -> executor?.startDrag(event.x, event.y)
                is GestureEvent.DragMove -> executor?.moveDrag(event.x, event.y)
                is GestureEvent.DragEnd -> executor?.endDrag(event.x, event.y)
                is GestureEvent.Scroll -> executor?.performScroll(
                    event.startX,
                    event.startY,
                    event.dx,
                    event.dy,
                )
                is GestureEvent.VolumeStep -> executor?.adjustMediaVolume(event.direction)
                GestureEvent.Home -> executor?.performHome()
                GestureEvent.SystemBack -> executor?.performBack()
                is GestureEvent.SwitchRecentApp -> executor?.performSwitchRecentApp(event.direction)
                GestureEvent.TakeScreenshot -> executor?.performScreenshot()
                GestureEvent.ActivateVoice -> {
                    executor?.triggerHapticPulse(heavy = true)
                    TrackingStateBus.emitCursorPulse()
                    voiceController.startListening()
                }
                is GestureEvent.ClutchToggled -> {
                    isPausedManually = event.paused
                    executor?.triggerHapticPulse(heavy = true)
                    TrackingStateBus.emitCursorPulse()
                    updateNotification()
                }
            }
        }
    }

    private fun stopCameraAndLandmarker() {
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        runCatching { handLandmarker?.close() }
        handLandmarker = null
        cameraExecutor?.shutdown()
        cameraExecutor = null
    }

    private fun stopTrackingAndSelf() {
        stopCameraAndLandmarker()
        voiceController.stopAndRelease()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(channel)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val togglePauseIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, HandTrackingForegroundService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val stopIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, HandTrackingForegroundService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val titleRes = when {
            isVoiceListening.get() -> R.string.notification_title_voice
            isPausedManually -> R.string.notification_title_paused
            else -> R.string.notification_title_active
        }
        val textRes = when {
            isVoiceListening.get() -> R.string.notification_text_voice
            isPausedManually -> R.string.notification_text_paused
            else -> R.string.notification_text_active
        }
        val toggleLabel = if (isPausedManually) {
            getString(R.string.notification_action_resume)
        } else {
            getString(R.string.notification_action_pause)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hud_notification)
            .setContentTitle(getString(titleRes))
            .setContentText(getString(textRes))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent)
            .addAction(0, toggleLabel, togglePauseIntent)
            .addAction(0, getString(R.string.notification_action_stop), stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "jarvis_air_tracking_channel"
        private const val NOTIFICATION_ID = 4107
        const val ACTION_START = "com.example.action.START_TRACKING"
        const val ACTION_STOP = "com.example.action.STOP_TRACKING"
        const val ACTION_TOGGLE_PAUSE = "com.example.action.TOGGLE_PAUSE"

        fun start(context: Context) {
            val intent = Intent(context, HandTrackingForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, HandTrackingForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun togglePause(context: Context) {
            val intent = Intent(context, HandTrackingForegroundService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            }
            context.startService(intent)
        }
    }
}
