package com.visionoverlay.detector

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.exp

/**
 * Desenha as caixas na taxa da tela (60/90/120 Hz), não na taxa do modelo:
 * entre uma detecção e outra a caixa desliza até o alvo e prevê o movimento.
 * Só os cantos são desenhados (finos) para não atrapalhar a própria captura.
 */
class OverlayView(context: Context) : View(context) {

    private class Shown(var target: Tracker.Track, var box: Box) {
        var alpha = 0f
        var gone = false
    }

    private val shown = LinkedHashMap<Int, Shown>()
    private var screenWidth = 1
    private var screenHeight = 1
    private var animating = false
    private var lastFrame = 0L
    private val location = IntArray(2)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2f * resources.displayMetrics.density
        color = Color.parseColor("#00E676")
    }

    private val frameCallback = Choreographer.FrameCallback { step() }

    /** Chamar na thread principal. */
    fun render(tracks: List<Tracker.Track>, screenWidth: Int, screenHeight: Int) {
        this.screenWidth = screenWidth
        this.screenHeight = screenHeight
        val ids = HashSet<Int>()
        for (t in tracks) {
            ids.add(t.id)
            val s = shown[t.id]
            if (s == null) {
                shown[t.id] = Shown(t, t.box)
            } else {
                s.target = t
                s.gone = false
            }
        }
        for ((id, s) in shown) if (id !in ids) s.gone = true
        start()
    }

    fun clear() {
        shown.clear()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        animating = false
        invalidate()
    }

    private fun start() {
        if (animating) return
        animating = true
        lastFrame = SystemClock.uptimeMillis()
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun step() {
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastFrame).coerceIn(1L, 64L).toFloat()
        lastFrame = now
        val move = 1f - exp(-dt / 45f)
        val fade = 1f - exp(-dt / 35f)
        var busy = false

        val iterator = shown.values.iterator()
        while (iterator.hasNext()) {
            val s = iterator.next()
            val t = s.target
            val age = now - t.seenAt
            // Compensa o atraso da inferência, sem extrapolar demais.
            val lead = age.coerceIn(0L, 200L).toFloat()
            val goal = t.box.shifted(t.vx * lead, t.vy * lead)
            val goalAlpha = if (s.gone) 0f else 1f
            val remaining = abs(goal.cx - s.box.cx) + abs(goal.cy - s.box.cy) +
                abs(goal.height - s.box.height)

            s.box = s.box.lerp(goal, move)
            s.alpha += (goalAlpha - s.alpha) * fade

            if (s.gone && s.alpha < 0.05f) {
                iterator.remove()
                busy = true
                continue
            }
            val moving = (t.vx != 0f || t.vy != 0f) && age < 200L
            if (moving || remaining > 0.001f || abs(goalAlpha - s.alpha) > 0.02f) busy = true
        }

        invalidate()
        if (busy) Choreographer.getInstance().postFrameCallback(frameCallback) else animating = false
    }

    override fun onDraw(canvas: Canvas) {
        // As caixas são relativas à tela inteira, mesmo que a janela comece abaixo dela.
        getLocationOnScreen(location)
        for (s in shown.values) {
            paint.alpha = (255 * s.alpha).toInt().coerceIn(0, 255)
            val l = s.box.left * screenWidth - location[0]
            val t = s.box.top * screenHeight - location[1]
            val r = s.box.right * screenWidth - location[0]
            val b = s.box.bottom * screenHeight - location[1]
            val c = minOf(r - l, b - t) * 0.25f
            canvas.drawLine(l, t, l + c, t, paint)
            canvas.drawLine(l, t, l, t + c, paint)
            canvas.drawLine(r, t, r - c, t, paint)
            canvas.drawLine(r, t, r, t + c, paint)
            canvas.drawLine(l, b, l + c, b, paint)
            canvas.drawLine(l, b, l, b - c, paint)
            canvas.drawLine(r, b, r - c, b, paint)
            canvas.drawLine(r, b, r, b - c, paint)
        }
    }
}
