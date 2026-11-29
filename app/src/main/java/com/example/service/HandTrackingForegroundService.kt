package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
import com.example.engine.ClassifierOutput
import com.example.engine.GestureEvent
import com.example.engine.HandGestureClassifier
import com.example.model.CursorMode
import com.example.model.LandmarkPoint
import com.example.model.TrackingSettings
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
import kotlin.math.hypot

/**
 * Foreground service hosting the front-camera CameraX pipeline and MediaPipe HandLandmarker
 * in LIVE_STREAM mode (automatically dropping stale frames with zero lag buildup).
 *
 * Battery / range / robustness features:
 *  - Adaptive analysis rate: full speed while a hand is present, ~7 fps when searching, ~3 fps when idle
 *    for a long time, and the camera is fully unbound while the screen is off.
 *  - Reused bitmaps (no per-frame allocation / GC churn) and a single draw for rotate + scale.
 *  - Close-range detection: when no hand is found the frame is alternately shown at normal and reduced
 *    scale (padded with black) so a hand held very close to the screen still fits the palm detector.
 *    Once tracking, the scale is locked (with hysteresis) so the tracker keeps a consistent view.
 *  - Lower MediaPipe presence / tracking thresholds so the tracker stops re-running palm detection (the
 *    "detection drops mid-way" problem) and a watchdog that un-sticks the pipeline if a result is lost.
 *  - Metric 3D world landmarks are forwarded so poses are recognised from front, back and side views.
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
    private var isCameraBound: Boolean = false

    private val isProcessingFrame = AtomicBoolean(false)
    private val isVoiceListening = AtomicBoolean(false)
    private var isPausedManually: Boolean = false

    @Volatile
    private var settingsSnapshot: TrackingSettings = TrackingSettings()

    // Frame scheduling & close-range scaling
    @Volatile
    private var lastAnalyzedMs: Long = 0L

    @Volatile
    private var lastHandSeenMs: Long = 0L

    @Volatile
    private var detectionScale: Float = 1f

    @Volatile
    private var inFlightScale: Float = 1f

    @Volatile
    private var inFlightAspect: Float = 0.75f
    private var searchFlip: Boolean = false

    // Reusable frame buffers (no per-frame allocations)
    private var rawBitmap: Bitmap? = null
    private var frameBitmap: Bitmap? = null
    private var frameCanvas: Canvas? = null
    private val frameMatrix = Matrix()
    private val framePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val srcRect = Rect()
    private val dstRect = RectF()

    private var screenReceiver: BroadcastReceiver? = null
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
        registerScreenReceiver()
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
        unregisterScreenReceiver()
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

    // ---------------------------------------------------------------------------------------------
    // Screen on/off: the camera must never run while the screen is off
    // ---------------------------------------------------------------------------------------------

    private fun registerScreenReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> suspendCamera()
                    Intent.ACTION_SCREEN_ON -> resumeCamera()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenReceiver = receiver
    }

    private fun unregisterScreenReceiver() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
    }

    private fun suspendCamera() {
        if (!isCameraBound) return
        runCatching { cameraProvider?.unbindAll() }
        isCameraBound = false
        isProcessingFrame.set(false)
        classifier.resetTracking()
        TrackingStateBus.hideHud()
        TrackingStateBus.updateRuntime {
            it.copy(fps = 0, activeGestureLabel = "Screen off - camera idle")
        }
    }

    private fun resumeCamera() {
        if (isCameraBound || handLandmarker == null || cameraProvider == null) return
        lastHandSeenMs = SystemClock.elapsedRealtime()
        runCatching { bindCameraUseCases() }.onFailure { err ->
            TrackingStateBus.updateRuntime {
                it.copy(statusError = "Camera resume failed: ${err.localizedMessage}")
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Engine start-up
    // ---------------------------------------------------------------------------------------------

    private fun startEngine() {
        serviceScope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                settingsSnapshot = settings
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
            // MediaPipe re-runs the (expensive, drop-prone) palm detector whenever presence / tracking
            // confidence falls below these values, so keeping them modest makes tracking far stickier.
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseBuilder.build())
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.5f)
                .setMinHandPresenceConfidence(0.45f)
                .setMinTrackingConfidence(0.45f)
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
                    cameraProvider = providerFuture.get()
                    lastHandSeenMs = SystemClock.elapsedRealtime()
                    bindCameraUseCases()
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

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        val executor = cameraExecutor ?: return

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
        isCameraBound = true
    }

    // ---------------------------------------------------------------------------------------------
    // Frame pipeline
    // ---------------------------------------------------------------------------------------------

    /** Minimum time between analysed frames. 0 = every camera frame. */
    private fun currentFrameIntervalMs(nowMs: Long): Long {
        if (!settingsSnapshot.batterySaver) return 0L
        val sinceHand = nowMs - lastHandSeenMs
        val paused = TrackingStateBus.runtimeState.value.isPausedByClutch
        return when {
            sinceHand < HAND_ACTIVE_WINDOW_MS -> if (paused) PAUSED_INTERVAL_MS else 0L
            sinceHand < DEEP_IDLE_AFTER_MS -> SEARCH_INTERVAL_MS
            else -> DEEP_IDLE_INTERVAL_MS
        }
    }

    private fun analyzeCameraFrame(imageProxy: ImageProxy) {
        try {
            val landmarker = handLandmarker ?: return
            val nowMs = SystemClock.elapsedRealtime()

            // Watchdog: if a result was ever lost, do not stay blocked forever
            if (isProcessingFrame.get() && nowMs - lastAnalyzedMs > RESULT_WATCHDOG_MS) {
                isProcessingFrame.set(false)
            }
            if (nowMs - lastAnalyzedMs < currentFrameIntervalMs(nowMs)) return
            if (!isProcessingFrame.compareAndSet(false, true)) return

            lastAnalyzedMs = nowMs
            val scale = detectionScale
            val frame = prepareFrame(imageProxy, scale)
            if (frame == null) {
                isProcessingFrame.set(false)
                return
            }
            inFlightScale = scale
            inFlightAspect = frame.width.toFloat() / frame.height.toFloat()

            val mpImage = BitmapImageBuilder(frame).build()
            landmarker.detectAsync(mpImage, SystemClock.uptimeMillis())
        } catch (_: Throwable) {
            isProcessingFrame.set(false)
        } finally {
            imageProxy.close()
        }
    }

    /**
     * Copies the camera frame into a reused bitmap, rotated upright and optionally shrunk into the middle
     * of the frame ([scale] < 1) so that a very close hand fits the detector's expected size range.
     */
    private fun prepareFrame(imageProxy: ImageProxy, scale: Float): Bitmap? {
        val plane = imageProxy.planes[0]
        if (plane.pixelStride != 4) return null
        val srcW = imageProxy.width
        val srcH = imageProxy.height
        val bmpW = plane.rowStride / 4
        if (bmpW < srcW) return null

        var raw = rawBitmap
        if (raw == null || raw.width != bmpW || raw.height != srcH) {
            raw?.recycle()
            raw = Bitmap.createBitmap(bmpW, srcH, Bitmap.Config.ARGB_8888)
            rawBitmap = raw
        }
        val buffer = plane.buffer
        buffer.rewind()
        raw.copyPixelsFromBuffer(buffer)

        val rotation = imageProxy.imageInfo.rotationDegrees
        val swap = rotation == 90 || rotation == 270
        val outW = if (swap) srcH else srcW
        val outH = if (swap) srcW else srcH

        var frame = frameBitmap
        var canvas = frameCanvas
        if (frame == null || canvas == null || frame.width != outW || frame.height != outH) {
            frame?.recycle()
            frame = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            canvas = Canvas(frame)
            frameBitmap = frame
            frameCanvas = canvas
        }

        if (scale < 0.999f) canvas.drawColor(Color.BLACK)
        frameMatrix.reset()
        frameMatrix.postTranslate(-srcW / 2f, -srcH / 2f)
        frameMatrix.postRotate(rotation.toFloat())
        frameMatrix.postScale(scale, scale)
        frameMatrix.postTranslate(outW / 2f, outH / 2f)
        srcRect.set(0, 0, srcW, srcH)
        dstRect.set(0f, 0f, srcW.toFloat(), srcH.toFloat())
        canvas.save()
        canvas.concat(frameMatrix)
        canvas.drawBitmap(raw, srcRect, dstRect, framePaint)
        canvas.restore()
        return frame
    }

    private fun remapToOriginalFrame(value: Float, scale: Float): Float {
        return if (scale >= 0.999f) value else (value - 0.5f) / scale + 0.5f
    }

    /**
     * Chooses the frame scale for the next analysed frame. While searching the scale alternates so both a
     * far hand and a very close hand can be found. Once a hand is tracked the scale only changes with
     * hysteresis (hand grew a lot / shrank a lot), because the tracker needs a consistent view.
     */
    private fun chooseNextScale(handTracked: Boolean, palmSize: Float) {
        val padding = settingsSnapshot.closeRangePadding
        if (padding < 0.02f) {
            detectionScale = 1f
            return
        }
        val near = 1f / (1f + 2f * padding)
        if (!handTracked) {
            searchFlip = !searchFlip
            detectionScale = if (searchFlip) near else 1f
            return
        }
        val current = detectionScale
        detectionScale = when {
            current >= 0.999f && palmSize > NEAR_ENTER_PALM -> near
            current < 0.999f && palmSize < NEAR_EXIT_PALM -> 1f
            current < 0.999f -> near
            else -> 1f
        }
    }

    private fun onLandmarkerResult(result: HandLandmarkerResult) {
        val scale = inFlightScale
        val aspect = inFlightAspect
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

        val executor = TrackingStateBus.accessibilityExecutor
        val hand = result.landmarks().firstOrNull()
        if (hand.isNullOrEmpty()) {
            chooseNextScale(handTracked = false, palmSize = 0f)
            publishOutput(classifier.onHandLost(now), executor)
            return
        }

        lastHandSeenMs = SystemClock.elapsedRealtime()
        val points = hand.map {
            LandmarkPoint(
                x = remapToOriginalFrame(it.x(), scale),
                y = remapToOriginalFrame(it.y(), scale),
                z = it.z() / scale,
            )
        }
        val palmSize = hypot((points[0].x - points[9].x) * aspect, points[0].y - points[9].y)
        chooseNextScale(handTracked = true, palmSize = palmSize)

        val world = result.worldLandmarks().firstOrNull()
            ?.takeIf { it.size >= 21 }
            ?.map { LandmarkPoint(it.x(), it.y(), it.z()) }

        val dm = resources.displayMetrics
        val output = classifier.processFrame(
            landmarks = points,
            timestampMs = now,
            screenWidthPx = dm.widthPixels,
            screenHeightPx = dm.heightPixels,
            aspectRatio = aspect,
            density = dm.density,
            worldLandmarks = world,
        )
        publishOutput(output, executor)
    }

    private fun publishOutput(
        output: ClassifierOutput,
        executor: com.example.data.AccessibilityActionExecutor?,
    ) {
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
                GestureEvent.AppSwitcherFlick -> executor?.performAppSwitcherFlick()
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
        isCameraBound = false
        cameraProvider = null
        runCatching { handLandmarker?.close() }
        handLandmarker = null
        cameraExecutor?.shutdown()
        cameraExecutor = null
        rawBitmap = null
        frameBitmap = null
        frameCanvas = null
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

        // Adaptive analysis rate (battery saver)
        private const val HAND_ACTIVE_WINDOW_MS = 1500L
        private const val DEEP_IDLE_AFTER_MS = 15_000L
        private const val SEARCH_INTERVAL_MS = 140L
        private const val DEEP_IDLE_INTERVAL_MS = 330L
        private const val PAUSED_INTERVAL_MS = 120L
        private const val RESULT_WATCHDOG_MS = 1000L

        // Close-range scaling hysteresis (palm length as a fraction of frame height)
        private const val NEAR_ENTER_PALM = 0.26f
        private const val NEAR_EXIT_PALM = 0.15f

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
