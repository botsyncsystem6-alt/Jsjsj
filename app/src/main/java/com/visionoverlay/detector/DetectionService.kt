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
        /** Recebe os frames e segue o movimento: nunca espera pela IA. */
        val motionThread = HandlerThread("MotionThread").apply { start() }
        val motionHandler = Handler(motionThread.looper)
        /** Só roda a IA. */
        val detectThread = HandlerThread("DetectionThread").apply { start() }
        val detectHandler = Handler(detectThread.looper)
        @Volatile var detector: PersonDetector? = null

        // Os campos abaixo pertencem à thread de movimento.
        var reader: ImageReader? = null
        var display: VirtualDisplay? = null
        val tracker = Tracker()
        var ready = false
        var busy = false
        /** Frame mais novo ainda não analisado / frame que está na IA. */
        var latest: Bitmap? = null
        var work: Bitmap? = null
        var fresh = false
        var frameWidth = 0
        var frameHeight = 0
        var gray: GrayFrame? = null
        var workGray: GrayFrame? = null
        /** Onde as caixas estavam no frame que está na IA. */
        var workBoxes: Map<Int, Box> = emptyMap()
        var workSide = 0
        var plan = ScanPlan(416, 640, 3)
        /** Soma do movimento da tela, para levar ao presente o que a IA achou. */
        var panX = 0f
        var panY = 0f
        var workPanX = 0f
        var workPanY = 0f
        var screenWidth = 0
        var screenHeight = 0
        var lastReport = 0L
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
        startForeground(NOTIFICATION_ID, buildNotification(getString(R.string.notification_text)))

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
        s.plan = when (performanceMode) {
            PERFORMANCE_HIGH -> ScanPlan(512, 640, 2)
            PERFORMANCE_BATTERY_SAVER -> ScanPlan(352, 512, 4)
            else -> ScanPlan(416, 640, 3)
        }
        session = s
        addOverlay()
        startCapture(s)
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .registerDisplayListener(displayListener, mainHandler)

        s.detectHandler.post {
            try {
                val model = if (performanceMode == PERFORMANCE_HIGH) {
                    PersonDetector.PRECISE_MODEL
                } else {
                    PersonDetector.FAST_MODEL
                }
                val detector = PersonDetector(this, model)
                val metrics = realMetrics()
                val (w, h) = captureSize(metrics.widthPixels, metrics.heightPixels)
                detector.warmUp(w, h, s.plan.fast, s.plan.full)
                s.detector = detector
                s.motionHandler.post {
                    s.ready = true
                    dispatch(s)
                }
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
        val scale = minOf(1f, 960f / maxOf(width, height))
        return (width * scale).toInt() to (height * scale).toInt()
    }

    private fun newReader(s: Session, width: Int, height: Int): ImageReader {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ r ->
            if (!s.running) return@setOnImageAvailableListener
            try {
                r.acquireLatestImage()?.use { onFrame(s, it) }
            } catch (e: Exception) {
                Log.w(TAG, "Frame descartado: ${e.message}")
            }
        }, s.motionHandler)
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
            s.motionHandler
        )
    }

    /** Rotação: sem isto as caixas ficam fora do lugar e do tamanho. */
    private fun onScreenMayHaveChanged() {
        val s = session ?: return
        val metrics = realMetrics()
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        s.motionHandler.post {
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
            old?.close()
            s.latest = null
            s.work = null
            s.fresh = false
            s.gray = null
            s.tracker.reset()
            s.plan.reset()
            mainHandler.post { overlayView?.clear() }
        }
    }

    private fun stopCapture(s: Session) {
        s.running = false
        s.display?.release()
        s.projection.stop()
        // Libera cada recurso na própria thread que o usa.
        s.motionHandler.post {
            s.reader?.setOnImageAvailableListener(null, null)
            s.reader?.close()
            s.motionThread.quitSafely()
        }
        s.detectHandler.post {
            s.detector?.close()
            s.detectThread.quitSafely()
        }
    }

    // ---------------------------------------------------------------------
    // Movimento (todo frame) e IA (quando está livre)
    // ---------------------------------------------------------------------

    private fun onFrame(s: Session, image: Image) {
        val plane = image.planes[0]
        val paddedWidth = plane.rowStride / plane.pixelStride
        var bitmap = s.latest
        if (bitmap == null || bitmap.width != paddedWidth || bitmap.height != image.height) {
            bitmap = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            s.latest = bitmap
        }
        plane.buffer.rewind()
        bitmap.copyPixelsFromBuffer(plane.buffer)
        s.frameWidth = image.width
        s.frameHeight = image.height
        s.fresh = true

        val gray = toGray(image)
        val previous = s.gray
        s.gray = gray
        if (previous != null && previous.width == gray.width && previous.height == gray.height) {
            val pan = Motion.global(previous, gray)
            s.panX += pan.dx
            s.panY += pan.dy
            s.tracker.follow(previous, gray, pan)
            publish(s)
        }
        dispatch(s)
    }

    /** Reduz para ~320 px no lado maior, usando o canal verde. */
    private fun toGray(image: Image): GrayFrame {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val step = maxOf(1, maxOf(image.width, image.height) / 320)
        val gray = GrayFrame(image.width / step, image.height / step)
        var i = 0
        for (y in 0 until gray.height) {
            var offset = y * step * plane.rowStride + 1
            for (x in 0 until gray.width) {
                gray.data[i++] = buffer.get(offset)
                offset += step * plane.pixelStride
            }
        }
        return gray
    }

    private fun dispatch(s: Session) {
        val detector = s.detector
        if (!s.running || !s.ready || s.busy || detector == null) return
        val newFrame = s.fresh
        if (!newFrame && (s.work == null || s.workGray == null)) return
        val side = s.plan.next(newFrame, s.tracker.needsAnotherPass()) ?: return
        if (newFrame) {
            val free = s.work
            s.work = s.latest
            s.latest = free
            s.fresh = false
            s.workGray = s.gray
            s.workPanX = s.panX
            s.workPanY = s.panY
        }
        // Mesmo instante do frame analisado (sem frame novo, nada se mexeu desde então).
        s.workBoxes = s.tracker.snapshot()
        s.workSide = side
        val bitmap = s.work ?: return
        val gray = s.workGray ?: return
        val width = s.frameWidth
        val height = s.frameHeight
        s.busy = true
        s.detectHandler.post {
            val started = SystemClock.uptimeMillis()
            val found = try {
                if (s.running) detector.detect(bitmap, width, height, side) else null
            } catch (e: Exception) {
                Log.e(TAG, "Erro na análise", e)
                null
            }
            val took = SystemClock.uptimeMillis() - started
            s.motionHandler.post {
                s.busy = false
                if (found != null) {
                    onDetections(s, found, gray)
                    report(s, took, side)
                    dispatch(s)
                }
            }
        }
    }

    /** A IA respondeu sobre um frame antigo: traz o resultado para o frame atual. */
    private fun onDetections(s: Session, found: List<Detection>, then: GrayFrame) {
        val now = s.gray ?: return
        if (now.width != then.width || now.height != then.height) return
        val pan = Motion.Shift(s.panX - s.workPanX, s.panY - s.workPanY, true)
        s.tracker.update(
            found,
            then = s.workBoxes,
            advance = { box ->
                if (now === then) {
                    box
                } else {
                    val m = Motion.box(then, now, box, pan, 24)
                    val use = if (m.ok) m else pan
                    box.shifted(use.dx / now.width, use.dy / now.height)
                }
            },
            detectable = { s.plan.detectable(it, s.workSide, s.frameWidth, s.frameHeight) }
        )
        publish(s)
    }

    private fun publish(s: Session) {
        val tracks = s.tracker.visible
        val width = s.screenWidth
        val height = s.screenHeight
        mainHandler.post {
            if (session === s) overlayView?.render(tracks, width, height)
        }
    }

    /** Mostra na notificação quanto a IA está demorando neste aparelho. */
    private fun report(s: Session, millis: Long, side: Int) {
        val now = SystemClock.uptimeMillis()
        if (now - s.lastReport < 2000L) return
        s.lastReport = now
        mainHandler.post {
            if (session === s) {
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, buildNotification("IA: $millis ms por análise (entrada $side)"))
            }
        }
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

    private fun buildNotification(text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setOnlyAlertOnce(true)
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
