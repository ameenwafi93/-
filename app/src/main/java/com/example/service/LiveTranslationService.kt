package com.example.service

import android.Manifest
import android.app.Activity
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
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.ai.GeminiTranslator
import com.example.data.PreferencesRepository
import com.example.data.TranslationSessionManager
import com.example.model.CaptionSourceType
import com.example.model.CaptureSourceMode
import com.example.model.OverlayPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

class LiveTranslationService : Service() {

    companion object {
        private const val TAG = "LiveTranslationService"
        private const val CHANNEL_ID = "tarjim_live_channel"
        private const val NOTIFICATION_ID = 4102

        const val ACTION_START = "com.example.action.START_TRANSLATION"
        const val ACTION_STOP = "com.example.action.STOP_TRANSLATION"
        const val ACTION_CAPTURE_SCREEN = "com.example.action.CAPTURE_SCREEN_NOW"

        const val EXTRA_CAPTURE_MODE = "extra_capture_mode"
        const val EXTRA_PROJECTION_RESULT_CODE = "extra_projection_result_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"

        private const val CHUNK_MAX_SAMPLES = WavEncoder.SAMPLE_RATE * 28 / 10 // 2.8 seconds
        private const val CHUNK_MIN_SAMPLES = WavEncoder.SAMPLE_RATE * 8 / 10  // 0.8 seconds
        private const val READ_FRAME_SAMPLES = WavEncoder.SAMPLE_RATE / 10     // 100ms
        private const val SILENCE_FLUSH_FRAMES = 6                              // 600ms pause
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var preferencesRepository: PreferencesRepository
    private var currentPrefs = OverlayPreferences()

    private var windowManager: WindowManager? = null
    private var overlayView: ComposeView? = null
    private var overlayLifecycleOwner: OverlayLifecycleOwner? = null
    private var overlayLayoutParams: WindowManager.LayoutParams? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var audioRecord: AudioRecord? = null

    private var audioCaptureJob: Job? = null
    private var audioTranslateJob: Job? = null
    private var screenAutoJob: Job? = null
    private var prefsJob: Job? = null

    private val audioChunkChannel = Channel<ByteArray>(
        capacity = 2,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private var lastFrameSignature: IntArray? = null
    private var isPausedFlag = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system or user")
            serviceScope.launch {
                stopAllAndFinish()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        preferencesRepository = PreferencesRepository(applicationContext)
        windowManager = getSystemService(WindowManager::class.java)
        createNotificationChannel()

        prefsJob = serviceScope.launch {
            preferencesRepository.preferencesFlow.collectLatest { prefs ->
                currentPrefs = prefs
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAllAndFinish()
                return START_NOT_STICKY
            }
            ACTION_CAPTURE_SCREEN -> {
                serviceScope.launch { captureAndTranslateScreenOnce(force = true) }
                return START_STICKY
            }
            ACTION_START, null -> {
                val modeName = intent?.getStringExtra(EXTRA_CAPTURE_MODE)
                val mode = modeName?.let {
                    runCatching { CaptureSourceMode.valueOf(it) }.getOrNull()
                } ?: currentPrefs.captureMode

                val resultCode = intent?.getIntExtra(
                    EXTRA_PROJECTION_RESULT_CODE,
                    Activity.RESULT_CANCELED
                ) ?: Activity.RESULT_CANCELED
                val projectionData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent?.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent?.getParcelableExtra(EXTRA_PROJECTION_DATA)
                }

                startSession(mode, resultCode, projectionData)
            }
        }
        return START_STICKY
    }

    private fun startSession(
        mode: CaptureSourceMode,
        resultCode: Int,
        projectionData: Intent?
    ) {
        stopCaptureHardware()

        val needsProjection = mode != CaptureSourceMode.MICROPHONE
        val hasProjectionGrant = needsProjection &&
            resultCode == Activity.RESULT_OK &&
            projectionData != null

        val fgsType = if (hasProjectionGrant && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }

        val notification = buildNotification(hasScreenCapture = hasProjectionGrant)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && fgsType != 0) {
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (needsProjection && !hasProjectionGrant) {
            TranslationSessionManager.reportError("لم يتم منح إذن التقاط الشاشة والصوت الداخلي.")
            stopAllAndFinish()
            return
        }

        if (hasProjectionGrant) {
            val mpManager = getSystemService(MediaProjectionManager::class.java)
            mediaProjection = mpManager.getMediaProjection(resultCode, projectionData!!)
            mediaProjection?.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
        }

        isPausedFlag = false
        TranslationSessionManager.setRunning(
            running = true,
            mode = mode,
            status = when (mode) {
                CaptureSourceMode.INTERNAL_AUDIO_AND_SCREEN -> "يلتقط صوت الهاتف + نصوص الشاشة"
                CaptureSourceMode.INTERNAL_AUDIO_ONLY -> "يلتقط صوت التطبيقات الداخلي"
                CaptureSourceMode.SCREEN_TEXT_ONLY -> "يراقب النصوص الظاهرة على الشاشة"
                CaptureSourceMode.MICROPHONE -> "يستمع عبر الميكروفون المباشر"
            }
        )

        showOverlayIfPermitted(hasScreenCapture = hasProjectionGrant)

        if (hasProjectionGrant &&
            (mode == CaptureSourceMode.INTERNAL_AUDIO_AND_SCREEN ||
                mode == CaptureSourceMode.SCREEN_TEXT_ONLY)
        ) {
            setupVirtualDisplayAndReader()
            startScreenAutoTranslator(mode)
        }

        when (mode) {
            CaptureSourceMode.INTERNAL_AUDIO_AND_SCREEN,
            CaptureSourceMode.INTERNAL_AUDIO_ONLY -> {
                startAudioTranslationWorker(CaptionSourceType.INTERNAL_AUDIO)
                startAudioRecording(usePlaybackCapture = true)
            }
            CaptureSourceMode.MICROPHONE -> {
                startAudioTranslationWorker(CaptionSourceType.MICROPHONE)
                startAudioRecording(usePlaybackCapture = false)
            }
            CaptureSourceMode.SCREEN_TEXT_ONLY -> {
                // Screen-only mode uses imageReader loop
            }
        }
    }

    private fun showOverlayIfPermitted(hasScreenCapture: Boolean) {
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted; running headless with in-app transcript")
            return
        }
        if (overlayView != null) return

        val wm = windowManager ?: return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 140
        }
        overlayLayoutParams = params

        val lifecycleOwner = OverlayLifecycleOwner().also {
            it.onCreate()
            overlayLifecycleOwner = it
        }

        val composeView = ComposeView(this).apply {
            lifecycleOwner.attachToView(this)
            setContent {
                val sessionState by TranslationSessionManager.state.collectAsState()
                val prefs by preferencesRepository.preferencesFlow.collectAsState(
                    initial = currentPrefs
                )
                FloatingSubtitleOverlay(
                    sessionState = sessionState,
                    preferences = prefs,
                    hasScreenCapture = hasScreenCapture,
                    onDragBy = { dx, dy ->
                        val p = overlayLayoutParams ?: return@FloatingSubtitleOverlay
                        p.x += dx
                        p.y += dy
                        runCatching { wm.updateViewLayout(this, p) }
                    },
                    onToggleExpand = {
                        serviceScope.launch {
                            preferencesRepository.updateOverlayExpanded(!prefs.isOverlayExpanded)
                        }
                    },
                    onTogglePause = {
                        isPausedFlag = !isPausedFlag
                        TranslationSessionManager.setPaused(isPausedFlag)
                    },
                    onCaptureScreenNow = {
                        serviceScope.launch { captureAndTranslateScreenOnce(force = true) }
                    },
                    onStopService = {
                        stopAllAndFinish()
                    }
                )
            }
        }
        overlayView = composeView
        wm.addView(composeView, params)
    }

    private fun startAudioRecording(usePlaybackCapture: Boolean) {
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            TranslationSessionManager.reportError(getString(R.string.error_audio_permission_needed))
            return
        }

        val bufferSize = maxOf(
            AudioRecord.getMinBufferSize(
                WavEncoder.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ) * 2,
            READ_FRAME_SAMPLES * 4
        )

        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(WavEncoder.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        val recorder = try {
            if (usePlaybackCapture && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val projection = mediaProjection ?: run {
                    TranslationSessionManager.reportError("تعذر تهيئة التقاط صوت التطبيقات.")
                    return
                }
                val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()

                AudioRecord.Builder()
                    .setAudioFormat(audioFormat)
                    .setBufferSizeInBytes(bufferSize)
                    .setAudioPlaybackCaptureConfig(captureConfig)
                    .build()
            } else {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    WavEncoder.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize AudioRecord", e)
            TranslationSessionManager.reportError(
                "تعذر بدء التقاط الصوت: ${e.localizedMessage ?: "تأكد من منح الأذونات"}"
            )
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            TranslationSessionManager.reportError("تعذر تهيئة مسجل الصوت.")
            return
        }

        audioRecord = recorder
        recorder.startRecording()

        audioCaptureJob?.cancel()
        audioCaptureJob = serviceScope.launch(Dispatchers.IO) {
            val frame = ShortArray(READ_FRAME_SAMPLES)
            val speechBuffer = ShortArray(CHUNK_MAX_SAMPLES)
            var bufferedSamples = 0
            var silentFramesAfterSpeech = 0

            while (isActive) {
                val read = recorder.read(frame, 0, frame.size)
                if (read <= 0) {
                    delay(30)
                    continue
                }

                if (isPausedFlag) {
                    TranslationSessionManager.updateAudioLevel(0f)
                    bufferedSamples = 0
                    silentFramesAfterSpeech = 0
                    delay(100)
                    continue
                }

                val level = WavEncoder.computeNormalizedRms(frame, read)
                TranslationSessionManager.updateAudioLevel(level)

                val threshold = if (usePlaybackCapture) 95.0 else 155.0
                val hasEnergy = WavEncoder.hasSpeechEnergy(frame, read, threshold)

                if (hasEnergy || bufferedSamples > 0) {
                    val spaceLeft = CHUNK_MAX_SAMPLES - bufferedSamples
                    val copyCount = minOf(read, spaceLeft)
                    System.arraycopy(frame, 0, speechBuffer, bufferedSamples, copyCount)
                    bufferedSamples += copyCount

                    if (hasEnergy) {
                        silentFramesAfterSpeech = 0
                    } else {
                        silentFramesAfterSpeech++
                    }

                    val shouldFlush = bufferedSamples >= CHUNK_MAX_SAMPLES ||
                        (bufferedSamples >= CHUNK_MIN_SAMPLES && silentFramesAfterSpeech >= SILENCE_FLUSH_FRAMES)

                    if (shouldFlush) {
                        if (WavEncoder.hasSpeechEnergy(speechBuffer, bufferedSamples, threshold * 0.8)) {
                            val wav = WavEncoder.encodePcmToWav(speechBuffer, bufferedSamples)
                            audioChunkChannel.trySend(wav)
                        }
                        bufferedSamples = 0
                        silentFramesAfterSpeech = 0
                    }
                }
            }
        }
    }

    private fun startAudioTranslationWorker(sourceType: CaptionSourceType) {
        audioTranslateJob?.cancel()
        audioTranslateJob = serviceScope.launch(Dispatchers.IO) {
            for (wavBytes in audioChunkChannel) {
                if (isPausedFlag) continue
                TranslationSessionManager.setAudioProcessing(true)
                try {
                    val result = GeminiTranslator.translateAudioChunk(
                        wavBytes = wavBytes,
                        sourceLangCode = currentPrefs.sourceLangCode,
                        targetLangCode = currentPrefs.targetLangCode,
                        speedMode = currentPrefs.speedMode
                    )
                    if (result.hasContent) {
                        TranslationSessionManager.publishCaption(
                            sourceType = sourceType,
                            detectedLanguage = result.detectedLanguage,
                            originalText = result.originalText,
                            translatedText = result.translatedText
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Audio translation chunk error", e)
                    TranslationSessionManager.reportError(
                        e.localizedMessage ?: "تعذر ترجمة الصوت حالياً"
                    )
                } finally {
                    TranslationSessionManager.setAudioProcessing(false)
                }
            }
        }
    }

    private fun setupVirtualDisplayAndReader() {
        val projection = mediaProjection ?: return
        val wm = windowManager ?: return

        val (screenW, screenH, densityDpi) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            val dpi = resources.configuration.densityDpi
            Triple(bounds.width(), bounds.height(), dpi)
        } else {
            val metrics = resources.displayMetrics
            Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        }

        val scale = if (screenW > 720) 720f / screenW else 1f
        val capW = (screenW * scale).toInt().coerceAtLeast(360)
        val capH = (screenH * scale).toInt().coerceAtLeast(640)

        imageReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection.createVirtualDisplay(
            "TarjimScreenCapture",
            capW,
            capH,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        )
    }

    private fun startScreenAutoTranslator(mode: CaptureSourceMode) {
        screenAutoJob?.cancel()
        screenAutoJob = serviceScope.launch(Dispatchers.IO) {
            // Brief settle delay before first automatic screen read
            delay(1400)
            while (isActive) {
                if (!isPausedFlag &&
                    (mode == CaptureSourceMode.SCREEN_TEXT_ONLY || currentPrefs.autoTranslateScreenText)
                ) {
                    captureAndTranslateScreenOnce(force = false)
                }
                val intervalMs = if (mode == CaptureSourceMode.SCREEN_TEXT_ONLY) 2400L else 3600L
                delay(intervalMs)
            }
        }
    }

    private suspend fun captureAndTranslateScreenOnce(force: Boolean) {
        val bitmap = acquireLatestScreenBitmap() ?: return
        try {
            val sig = computeLumaSignature(bitmap)
            if (!force && lastFrameSignature != null && isFrameSimilar(lastFrameSignature!!, sig)) {
                return
            }
            lastFrameSignature = sig

            TranslationSessionManager.setScreenProcessing(true)
            val result = GeminiTranslator.translateScreenBitmap(
                bitmap = bitmap,
                sourceLangCode = currentPrefs.sourceLangCode,
                targetLangCode = currentPrefs.targetLangCode,
                speedMode = currentPrefs.speedMode
            )
            if (result.hasContent) {
                TranslationSessionManager.publishCaption(
                    sourceType = CaptionSourceType.SCREEN_TEXT,
                    detectedLanguage = result.detectedLanguage,
                    originalText = result.originalText,
                    translatedText = result.translatedText
                )
            } else if (force) {
                TranslationSessionManager.updateStatus("لم يُعثر على نص واضح على الشاشة")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Screen translation failed", e)
            if (force) {
                TranslationSessionManager.reportError(
                    e.localizedMessage ?: "تعذرت قراءة النص من الشاشة"
                )
            }
        } finally {
            TranslationSessionManager.setScreenProcessing(false)
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun acquireLatestScreenBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        val image = reader.acquireLatestImage() ?: return null
        return try {
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val rawBitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            rawBitmap.copyPixelsFromBuffer(buffer)
            if (rowPadding == 0) {
                rawBitmap
            } else {
                val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height)
                rawBitmap.recycle()
                cropped
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to acquire screen bitmap", e)
            null
        } finally {
            image.close()
        }
    }

    private fun computeLumaSignature(bitmap: Bitmap): IntArray {
        val thumb = Bitmap.createScaledBitmap(bitmap, 12, 12, true)
        val pixels = IntArray(144)
        thumb.getPixels(pixels, 0, 12, 0, 0, 12, 12)
        thumb.recycle()
        return IntArray(144) { i ->
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            (r * 3 + g * 6 + b) / 10
        }
    }

    private fun isFrameSimilar(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size) return false
        var totalDiff = 0
        for (i in a.indices) {
            totalDiff += abs(a[i] - b[i])
        }
        val avgDiff = totalDiff.toFloat() / a.size
        return avgDiff < 7.5f
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(hasScreenCapture: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, LiveTranslationService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_body))
            .setSmallIcon(R.drawable.ic_notif_translate)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .addAction(0, getString(R.string.notif_action_stop), stopIntent)

        if (hasScreenCapture) {
            val captureIntent = PendingIntent.getService(
                this,
                2,
                Intent(this, LiveTranslationService::class.java).apply { action = ACTION_CAPTURE_SCREEN },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, getString(R.string.notif_action_capture_screen), captureIntent)
        }

        return builder.build()
    }

    private fun stopCaptureHardware() {
        audioCaptureJob?.cancel()
        audioCaptureJob = null
        audioTranslateJob?.cancel()
        audioTranslateJob = null
        screenAutoJob?.cancel()
        screenAutoJob = null

        runCatching {
            audioRecord?.stop()
        }
        runCatching {
            audioRecord?.release()
        }
        audioRecord = null

        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { imageReader?.close() }
        imageReader = null

        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        lastFrameSignature = null
    }

    private fun removeOverlay() {
        overlayView?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        overlayView = null
        overlayLifecycleOwner?.onDestroy()
        overlayLifecycleOwner = null
        overlayLayoutParams = null
    }

    private fun stopAllAndFinish() {
        stopCaptureHardware()
        removeOverlay()
        TranslationSessionManager.setRunning(
            running = false,
            mode = currentPrefs.captureMode,
            status = "تم إيقاف الترجمة الفورية"
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopCaptureHardware()
        removeOverlay()
        prefsJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
