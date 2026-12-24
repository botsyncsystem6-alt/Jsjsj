package com.visionoverlay.detector

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.visionoverlay.MainActivity
import com.visionoverlay.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Serviço em primeiro plano responsável por todo o ciclo de vida sensível:
 * MediaProjection, captura de frames, inferência de IA, rastreamento e
 * overlay. Não executa cliques, não envia eventos de entrada e não interage
 * com outros processos — apenas lê pixels da tela e desenha por cima.
 */
class DetectionService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var windowManager: WindowManager? = null
    private var overlayView: OverlayView? = null

    private var personDetector: PersonDetector? = null
    private val tracker = Tracker()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val isProcessingFrame = AtomicBoolean(false)

    private var performanceMode: Int = PERFORMANCE_BALANCED
    private var lastProcessTimestamp = 0L

    private var captureWidth = 0
    private var captureHeight = 0
    private var screenDensity = 0

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> handleStop()
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE)
        val resultData = intent.getParcelableExtraCompat(EXTRA_RESULT_DATA)
        performanceMode = intent.getIntExtra(EXTRA_PERFORMANCE_MODE, PERFORMANCE_BALANCED)

        if (resultCode == Int.MIN_VALUE || resultData == null) {
            Log.e(TAG, "Dados de MediaProjection ausentes; encerrando serviço.")
            stopSelf()
            return
        }

        if (!PersonDetector.isModelAvailable(this)) {
            Log.e(TAG, getString(R.string.model_missing_error))
            stopSelf()
            return
        }

        startForeground(NOTIFICATION_ID, buildNotification())

        try {
            personDetector = PersonDetector(this)
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao carregar modelo de IA: ${e.message}")
            stopSelf()
            return
        }

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, resultData)
        mediaProjection = projection

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // O usuário revogou a permissão de captura pelo painel do sistema.
                handleStop()
            }
        }, null)

        startCapture(projection)
        addOverlay()

        DetectionState.setRunning(true)
    }

    private fun handleStop() {
        DetectionState.setRunning(false)
        tracker.reset()
        stopCapture()
        removeOverlay()
        personDetector?.close()
        personDetector = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---------------------------------------------------------------------
    // Captura (MediaProjection)
    // ---------------------------------------------------------------------

    private fun startCapture(projection: MediaProjection) {
        val metrics = DisplayMetrics()
        windowManager?.defaultDisplay?.getRealMetrics(metrics)
        screenDensity = metrics.densityDpi

        // Reduz a resolução de captura para diminuir custo de CPU/latência,
        // mantendo a mesma proporção da tela (necessário para que as
        // coordenadas normalizadas retornadas pelo modelo mapeiem
        // corretamente de volta para a tela real).
        val divisor: Double = when (performanceMode) {
            PERFORMANCE_BATTERY_SAVER -> 3.0
            PERFORMANCE_HIGH -> 1.5
            else -> 2.0
        }

        captureWidth = (metrics.widthPixels / divisor).toInt().coerceAtLeast(160)
        captureHeight = (metrics.heightPixels / divisor).toInt().coerceAtLeast(160)

        handlerThread = HandlerThread("DetectionThread").also { it.start() }
        backgroundHandler = Handler(handlerThread!!.looper)

        imageReader = ImageReader.newInstance(
            captureWidth,
            captureHeight,
            PixelFormat.RGBA_8888,
            2
        )

        imageReader?.setOnImageAvailableListener({ reader ->
            processLatestImage(reader)
        }, backgroundHandler)

        virtualDisplay = projection.createVirtualDisplay(
            "VisionOverlayCapture",
            captureWidth,
            captureHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            backgroundHandler
        )
    }

    private fun stopCapture() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
        handlerThread?.quitSafely()
        handlerThread = null
        backgroundHandler = null
    }

    private fun minFrameIntervalMs(): Long = when (performanceMode) {
        PERFORMANCE_BATTERY_SAVER -> 500L  // ~2 fps
        PERFORMANCE_HIGH -> 100L           // ~10 fps
        else -> 200L                       // ~5 fps (balanceado)
    }

    private fun processLatestImage(reader: ImageReader) {
        val now = System.currentTimeMillis()
        if (now - lastProcessTimestamp < minFrameIntervalMs()) {
            // Descarta o frame para manter a taxa alvo e não acumular fila.
            reader.acquireLatestImage()?.close()
            return
        }

        if (!isProcessingFrame.compareAndSet(false, true)) {
            reader.acquireLatestImage()?.close()
            return
        }

        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        }

        if (image == null) {
            isProcessingFrame.set(false)
            return
        }

        lastProcessTimestamp = now

        try {
            val bitmap = imageToBitmap(image)
            image.close()

            val detector = personDetector
            if (bitmap != null && detector != null) {
                serviceScope.launch {
                    try {
                        val detections = detector.detectPersons(bitmap)
                        val tracks = tracker.update(detections)
                        DetectionState.publish(tracks)
                        overlayView?.render(tracks)
                    } finally {
                        bitmap.recycle()
                        isProcessingFrame.set(false)
                    }
                }
            } else {
                isProcessingFrame.set(false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao processar frame: ${e.message}")
            image.close()
            isProcessingFrame.set(false)
        }
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap? {
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val bitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)

            if (rowPadding == 0) {
                bitmap
            } else {
                val cropped = Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
                bitmap.recycle()
                cropped
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------------
    // Overlay
    // ---------------------------------------------------------------------

    private fun addOverlay() {
        val wm = windowManager ?: return
        if (overlayView != null) return

        val view = OverlayView(this)
        overlayView = view

        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            Log.e(TAG, "Não foi possível adicionar o overlay: ${e.message}")
        }
    }

    private fun removeOverlay() {
        val wm = windowManager ?: return
        val view = overlayView ?: return
        view.clear()
        try {
            wm.removeView(view)
        } catch (e: Exception) {
            // view já pode ter sido removida
        }
        overlayView = null
    }

    // ---------------------------------------------------------------------
    // Notificação obrigatória do serviço em primeiro plano
    // ---------------------------------------------------------------------

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handleStop()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DetectionService"
        private const val CHANNEL_ID = "vision_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.visionoverlay.action.START"
        const val ACTION_STOP = "com.visionoverlay.action.STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_PERFORMANCE_MODE = "extra_performance_mode"

        const val PERFORMANCE_BATTERY_SAVER = 0
        const val PERFORMANCE_BALANCED = 1
        const val PERFORMANCE_HIGH = 2
    }
}

private fun Intent.getParcelableExtraCompat(key: String): Intent? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(key, Intent::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(key)
    }
}
