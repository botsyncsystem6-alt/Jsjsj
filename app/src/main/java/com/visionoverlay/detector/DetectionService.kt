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
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.visionoverlay.MainActivity
import com.visionoverlay.R
import java.util.concurrent.atomic.AtomicReference

/**
 * Serviço em primeiro plano responsável por todo o ciclo de vida sensível:
 * MediaProjection, captura de frames, inferência de IA, rastreamento e
 * overlay. Não executa cliques, não envia eventos de entrada e não interage
 * com outros processos — apenas lê pixels da tela e desenha por cima.
 */
class DetectionService : Service() {

    /** Tudo o que pertence a uma sessão de captura. */
    private inner class Session(val projection: MediaProjection) {
        @Volatile var running = true
        val captureThread = HandlerThread("CaptureThread").apply { start() }
        val captureHandler = Handler(captureThread.looper)
        val detectThread = HandlerThread("DetectionThread").apply { start() }
        val detectHandler = Handler(detectThread.looper)
        /** Frame mais novo ainda não analisado. */
        val pending = AtomicReference<Image?>(null)
        var reader: ImageReader? = null
        var display: VirtualDisplay? = null
        var detector: PersonDetector? = null
        val tracker = Tracker()
        var bitmap: Bitmap? = null
        var frameWidth = 0
        var frameHeight = 0
        var frameTime = 0L
        var screenWidth = 0
        var screenHeight = 0
    }

    private var session: Session? = null
    private var performanceMode: Int = PERFORMANCE_BALANCED
    private val mainHandler = Handler(Looper.getMainLooper())

    private var overlayManager: WindowManager? = null
    private var overlayView: OverlayView? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) = onScreenMayHaveChanged()
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> handleStop()
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        if (session != null) return
        // Precisa vir antes de qualquer saída, senão o Android derruba o app.
        startForeground(NOTIFICATION_ID, buildNotification())

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE)
        val resultData = intent.getParcelableExtraCompat(EXTRA_RESULT_DATA)
        performanceMode = intent.getIntExtra(EXTRA_PERFORMANCE_MODE, PERFORMANCE_BALANCED)

        if (resultCode == Int.MIN_VALUE || resultData == null) {
            fail("Permissão de captura ausente.")
            return
        }
        if (!PersonDetector.isModelAvailable(this)) {
            fail(getString(R.string.model_missing_error))
            return
        }

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, resultData)
        if (projection == null) {
            fail("Não foi possível iniciar a captura.")
            return
        }
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // O usuário revogou a captura pelo painel do sistema.
                handleStop()
            }
        }, mainHandler)

        val s = Session(projection)
        session = s
        addOverlay()
        startCapture(s)
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .registerDisplayListener(displayListener, mainHandler)

        s.detectHandler.post {
            try {
                s.detector = PersonDetector(this)
                detectLoop(s)
            } catch (e: Throwable) {
                Log.e(TAG, "Falha ao carregar o modelo", e)
                mainHandler.post { fail("Falha ao carregar o modelo de IA.") }
            }
        }
        DetectionState.setRunning(true)
    }

    private fun fail(message: String) {
        Log.e(TAG, message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        handleStop()
    }

    private fun handleStop() {
        DetectionState.setRunning(false)
        val s = session
        session = null
        if (s != null) {
            (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
                .unregisterDisplayListener(displayListener)
            stopCapture(s)
        }
        removeOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---------------------------------------------------------------------
    // Captura (MediaProjection)
    // ---------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun realMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .getDisplay(Display.DEFAULT_DISPLAY)
            .getRealMetrics(metrics)
        return metrics
    }

    /** Mesma proporção da tela, com o lado maior limitado. */
    private fun captureSize(width: Int, height: Int): Pair<Int, Int> {
        val limit = when (performanceMode) {
            PERFORMANCE_BATTERY_SAVER -> 640f
            PERFORMANCE_HIGH -> 1280f
            else -> 960f
        }
        val scale = minOf(1f, limit / maxOf(width, height))
        return (width * scale).toInt() to (height * scale).toInt()
    }

    private fun newReader(s: Session, width: Int, height: Int): ImageReader {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4)
        reader.setOnImageAvailableListener({ r ->
            try {
                val image = r.acquireLatestImage()
                if (image != null) s.pending.getAndSet(image)?.close()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Frame descartado: ${e.message}")
            }
        }, s.captureHandler)
        return reader
    }

    private fun startCapture(s: Session) {
        val metrics = realMetrics()
        s.screenWidth = metrics.widthPixels
        s.screenHeight = metrics.heightPixels
        val (width, height) = captureSize(s.screenWidth, s.screenHeight)
        val reader = newReader(s, width, height)
        s.reader = reader
        s.display = s.projection.createVirtualDisplay(
            "VisionOverlayCapture",
            width,
            height,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            s.captureHandler
        )
    }

    /** Rotação: sem isto as caixas ficam fora do lugar e do tamanho. */
    private fun onScreenMayHaveChanged() {
        val s = session ?: return
        val metrics = realMetrics()
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        overlayView?.clear()
        s.detectHandler.post {
            if (!s.running || (width == s.screenWidth && height == s.screenHeight)) return@post
            s.screenWidth = width
            s.screenHeight = height
            val (w, h) = captureSize(width, height)
            val old = s.reader
            val reader = newReader(s, w, h)
            s.reader = reader
            s.display?.resize(w, h, metrics.densityDpi)
            s.display?.surface = reader.surface
            old?.setOnImageAvailableListener(null, null)
            // Fecha o leitor antigo só depois de o callback dele terminar.
            s.captureHandler.post {
                s.pending.getAndSet(null)?.close()
                old?.close()
            }
            s.bitmap = null
            s.tracker.reset()
        }
    }

    private fun stopCapture(s: Session) {
        s.running = false
        s.display?.release()
        s.projection.stop()
        s.captureHandler.post { s.reader?.setOnImageAvailableListener(null, null) }
        s.captureThread.quitSafely()
        // Libera o modelo e o leitor na própria thread que os usa.
        s.detectHandler.post {
            s.captureThread.join()
            s.pending.getAndSet(null)?.close()
            s.reader?.close()
            s.detector?.close()
            s.detectThread.quitSafely()
        }
    }

    private fun minFrameIntervalMs(): Long = when (performanceMode) {
        PERFORMANCE_BATTERY_SAVER -> 300L
        PERFORMANCE_HIGH -> 0L
        else -> 60L
    }

    private fun detectLoop(s: Session) {
        if (!s.running) return
        val started = SystemClock.uptimeMillis()
        var delay = 8L
        try {
            val image = s.pending.getAndSet(null)
            if (image != null) {
                image.use { copyFrame(s, it) }
                s.frameTime = started
            }
            val bitmap = s.bitmap
            val detector = s.detector
            // Tela parada: só repete a análise se houver algo a confirmar ou remover.
            val again = image == null && s.tracker.needsAnotherPass()
            if (bitmap != null && detector != null && (image != null || again)) {
                val found = detector.detect(bitmap, s.frameWidth, s.frameHeight, performanceMode)
                val time = if (image != null) s.frameTime else started
                val tracks = s.tracker.update(found, time)
                val width = s.screenWidth
                val height = s.screenHeight
                mainHandler.post {
                    if (session === s) overlayView?.render(tracks, width, height)
                }
                delay = (minFrameIntervalMs() - (SystemClock.uptimeMillis() - started)).coerceAtLeast(1L)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao processar frame", e)
            delay = 200L
        }
        s.detectHandler.postDelayed({ detectLoop(s) }, delay)
    }

    private fun copyFrame(s: Session, image: Image) {
        val plane = image.planes[0]
        val paddedWidth = plane.rowStride / plane.pixelStride
        var bitmap = s.bitmap
        if (bitmap == null || bitmap.width != paddedWidth || bitmap.height != image.height) {
            bitmap = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            s.bitmap = bitmap
        }
        plane.buffer.rewind()
        bitmap.copyPixelsFromBuffer(plane.buffer)
        s.frameWidth = image.width
        s.frameHeight = image.height
    }

    // ---------------------------------------------------------------------
    // Overlay
    // ---------------------------------------------------------------------

    private fun addOverlay() {
        if (overlayView != null) return

        val accessibility = OverlayAccessibilityService.instance
        val context: Context = accessibility ?: this
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val view = OverlayView(context)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (accessibility != null) {
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Android 12+ bloqueia toques sob um overlay comum totalmente opaco.
            if (accessibility == null) alpha = 0.8f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            } else {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            wm.addView(view, params)
            overlayManager = wm
            overlayView = view
        } catch (e: Exception) {
            Log.e(TAG, "Não foi possível adicionar o overlay: ${e.message}")
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        view.clear()
        try {
            overlayManager?.removeView(view)
        } catch (e: Exception) {
            // a janela já pode ter sido removida pelo sistema
        }
        overlayView = null
        overlayManager = null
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
        if (session != null) handleStop()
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
