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
 * Desenha as caixas. As posições chegam a cada frame capturado; aqui só há um
 * pequeno deslize para não tremer. Só os cantos são desenhados (finos).
 */
class OverlayView(context: Context) : View(context) {

    private class Shown(var goal: Box) {
        var box = goal
        var alpha = 0.4f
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
        var changed = false
        for (t in tracks) {
            ids.add(t.id)
            val s = shown[t.id]
            if (s == null) {
                shown[t.id] = Shown(t.box)
                changed = true
            } else {
                // Ignora diferenças menores que um pixel ou dois.
                val moved = abs(s.goal.left - t.box.left) + abs(s.goal.top - t.box.top) +
                    abs(s.goal.right - t.box.right) + abs(s.goal.bottom - t.box.bottom) > 0.002f
                if (moved || s.gone) {
                    changed = true
                    s.goal = t.box
                    s.gone = false
                }
            }
        }
        for ((id, s) in shown) if (id !in ids && !s.gone) {
            s.gone = true
            changed = true
        }
        // Redesenhar sem mudança geraria frames novos na captura, sem parar.
        if (changed) start()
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
        lastFrame = SystemClock.uptimeMillis() - 8L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun step() {
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastFrame).coerceIn(1L, 64L).toFloat()
        lastFrame = now
        val move = 1f - exp(-dt / 20f)
        val fade = 1f - exp(-dt / 30f)
        var busy = false

        val iterator = shown.values.iterator()
        while (iterator.hasNext()) {
            val s = iterator.next()
            val remaining = abs(s.goal.cx - s.box.cx) + abs(s.goal.cy - s.box.cy) +
                abs(s.goal.height - s.box.height)
            if (remaining > 0.001f) {
                s.box = s.box.lerp(s.goal, move)
                busy = true
            } else {
                s.box = s.goal
            }
            val goalAlpha = if (s.gone) 0f else 1f
            s.alpha += (goalAlpha - s.alpha) * fade
            if (abs(goalAlpha - s.alpha) > 0.05f) busy = true else s.alpha = goalAlpha
            if (s.gone && s.alpha == 0f) iterator.remove()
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
