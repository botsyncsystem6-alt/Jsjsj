package com.visionoverlay.detector

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * View transparente desenhada por cima das outras telas via WindowManager.
 *
 * Não captura toque nem foco (ver flags em DetectionService), portanto não
 * interfere no uso normal do aparelho. Desenha apenas retângulos e rótulos
 * correspondentes às pessoas detectadas e rastreadas pelo Tracker.
 */
class OverlayView(context: Context) : View(context) {

    private var tracks: List<Tracker.Track> = emptyList()

    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = Color.parseColor("#00E676")
        isAntiAlias = true
    }

    private val textPaint = Paint().apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#00E676")
        textSize = 32f
        isAntiAlias = true
    }

    private val textBackgroundPaint = Paint().apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#AA000000")
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
    }

    fun render(tracks: List<Tracker.Track>) {
        this.tracks = tracks
        postInvalidate()
    }

    fun clear() {
        tracks = emptyList()
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (tracks.isEmpty()) return

        val scaleX = width.toFloat()
        val scaleY = height.toFloat()

        for (track in tracks) {
            // track.box está em coordenadas normalizadas (0..1).
            val box = RectF(
                track.box.left * scaleX,
                track.box.top * scaleY,
                track.box.right * scaleX,
                track.box.bottom * scaleY
            )

            canvas.drawRoundRect(box, 12f, 12f, boxPaint)

            val label = "Pessoa ${(track.score * 100).toInt()}%"
            val textWidth = textPaint.measureText(label)
            val labelTop = (box.top - 40f).coerceAtLeast(0f)

            canvas.drawRect(
                box.left,
                labelTop,
                box.left + textWidth + 16f,
                labelTop + 36f,
                textBackgroundPaint
            )
            canvas.drawText(label, box.left + 8f, labelTop + 28f, textPaint)
        }
    }
}
