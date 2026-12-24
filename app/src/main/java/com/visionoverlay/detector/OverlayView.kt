package com.visionoverlay.detector

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.exp

/**
 * Desenha as caixas e a linha que liga o pé da tela a cada uma. Cada pessoa tem
 * a sua cor, para saber qual linha é de quem.
 *
 * Nada aqui anima parado: redesenhar sem mudança geraria frames novos na captura.
 * E o miolo das caixas fica limpo, porque a IA também enxerga o que é desenhado.
 */
class OverlayView(context: Context) : View(context) {

    private class Shown(var goal: Box, val color: Int, val label: String, val born: Long) {
        var box = goal
        var alpha = 0.6f
        var gone = false
    }

    private val shown = LinkedHashMap<Int, Shown>()
    private var screenWidth = 1
    private var screenHeight = 1
    private var animating = false
    private var lastFrame = 0L
    private val location = IntArray(2)
    private val dp = resources.displayMetrics.density
    private val rect = RectF()

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * dp
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val frameCallback = Choreographer.FrameCallback { step() }

    /** Chamar na thread principal. */
    fun render(tracks: List<Tracker.Track>, screenWidth: Int, screenHeight: Int) {
        this.screenWidth = screenWidth
        this.screenHeight = screenHeight
        val ids = tracks.mapTo(HashSet()) { it.id }
        var changed = false
        for (t in tracks) {
            val s = shown[t.id]
            if (s == null) {
                // A mesma pessoa voltou com outro número: assume o lugar da antiga,
                // sem as duas na tela ao mesmo tempo.
                val old = shown.entries.firstOrNull { it.key !in ids && it.value.box.samePerson(t.box) }
                if (old != null) shown.remove(old.key)
                val now = SystemClock.uptimeMillis()
                shown[t.id] = if (old == null) {
                    Shown(t.box, COLORS[t.id % COLORS.size], "#${t.id + 1}", now)
                } else {
                    Shown(t.box, old.value.color, old.value.label, old.value.born).also {
                        it.box = old.value.box
                    }
                }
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
        val move = 1f - exp(-dt / 18f)
        val fade = 1f - exp(-dt / 25f)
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
            if (now - s.born < LOCK_MILLIS) busy = true
            if (s.gone && s.alpha == 0f) iterator.remove()
        }

        invalidate()
        if (busy) Choreographer.getInstance().postFrameCallback(frameCallback) else animating = false
    }

    override fun onDraw(canvas: Canvas) {
        // As caixas são relativas à tela inteira, mesmo que a janela comece abaixo dela.
        getLocationOnScreen(location)
        val originX = screenWidth / 2f - location[0]
        val originY = screenHeight - 6f * dp - location[1]
        val now = SystemClock.uptimeMillis()

        // Primeiro todas as linhas, para nenhuma passar por cima de uma caixa.
        for (s in shown.values) {
            val x = s.box.cx * screenWidth - location[0]
            val y = s.box.bottom * screenHeight - location[1]
            line(s, 5f, 0.18f)
            canvas.drawLine(originX, originY, x, y, stroke)
            line(s, 1.4f, 0.85f)
            canvas.drawLine(originX, originY, x, y, stroke)
            dot(s, 0.3f)
            canvas.drawCircle(x, y, 6f * dp, fill)
            dot(s, 1f)
            canvas.drawCircle(x, y, 2.8f * dp, fill)
        }

        for (s in shown.values) {
            // Travando no alvo: os cantos fecham na pessoa quando ela aparece.
            val p = ((now - s.born) / LOCK_MILLIS.toFloat()).coerceIn(0f, 1f)
            val open = (1f - p) * (1f - p) * 0.2f * s.box.width * screenWidth
            val l = s.box.left * screenWidth - location[0] - open
            val t = s.box.top * screenHeight - location[1] - open
            val r = s.box.right * screenWidth - location[0] + open
            val b = s.box.bottom * screenHeight - location[1] + open
            rect.set(l, t, r, b)

            line(s, 1f, 0.3f)
            canvas.drawRoundRect(rect, 6f * dp, 6f * dp, stroke)

            val c = minOf(r - l, b - t) * 0.24f
            line(s, 7f, 0.22f)
            corners(canvas, l, t, r, b, c)
            line(s, 2.6f, 1f)
            corners(canvas, l, t, r, b, c)

            tag(canvas, s, (l + r) / 2f, t)
        }

        if (shown.isNotEmpty()) {
            fill.color = Color.WHITE
            fill.alpha = 220
            canvas.drawCircle(originX, originY, 3.5f * dp, fill)
        }
    }

    private fun line(s: Shown, width: Float, strength: Float) {
        stroke.color = s.color
        stroke.strokeWidth = width * dp
        stroke.alpha = (255 * s.alpha * strength).toInt().coerceIn(0, 255)
    }

    private fun dot(s: Shown, strength: Float) {
        fill.color = s.color
        fill.alpha = (255 * s.alpha * strength).toInt().coerceIn(0, 255)
    }

    private fun corners(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, c: Float) {
        canvas.drawLine(l, t, l + c, t, stroke)
        canvas.drawLine(l, t, l, t + c, stroke)
        canvas.drawLine(r, t, r - c, t, stroke)
        canvas.drawLine(r, t, r, t + c, stroke)
        canvas.drawLine(l, b, l + c, b, stroke)
        canvas.drawLine(l, b, l, b - c, stroke)
        canvas.drawLine(r, b, r - c, b, stroke)
        canvas.drawLine(r, b, r, b - c, stroke)
    }

    /** Etiqueta com o número, acima da cabeça (ou dentro, se não couber). */
    private fun tag(canvas: Canvas, s: Shown, x: Float, top: Float) {
        val w = text.measureText(s.label) + 12f * dp
        val h = 16f * dp
        val above = top - h - 4f * dp
        val y = if (above + location[1] < 0) top + 4f * dp else above
        rect.set(x - w / 2f, y, x + w / 2f, y + h)
        fill.color = Color.rgb(8, 12, 20)
        fill.alpha = (200 * s.alpha).toInt()
        canvas.drawRoundRect(rect, h / 2f, h / 2f, fill)
        line(s, 1f, 0.9f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, stroke)
        text.color = s.color
        text.alpha = (255 * s.alpha).toInt().coerceIn(0, 255)
        canvas.drawText(s.label, x, y + h / 2f - (text.ascent() + text.descent()) / 2f, text)
    }

    private companion object {
        const val LOCK_MILLIS = 180L
        val COLORS = intArrayOf(
            Color.rgb(0, 229, 255),   // ciano
            Color.rgb(255, 64, 160),  // rosa
            Color.rgb(255, 214, 0),   // amarelo
            Color.rgb(118, 255, 3),   // verde
            Color.rgb(179, 136, 255), // violeta
            Color.rgb(255, 145, 0)    // laranja
        )
    }
}
