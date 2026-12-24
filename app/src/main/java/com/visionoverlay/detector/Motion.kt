package com.visionoverlay.detector

import kotlin.math.abs

/** Frame pequeno em tons de cinza, usado para seguir o movimento. */
class GrayFrame(val width: Int, val height: Int, val data: ByteArray = ByteArray(width * height)) {
    fun at(x: Int, y: Int): Int =
        data[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)].toInt() and 0xFF
}

/**
 * Comparação de blocos entre dois frames: muito mais barata que a IA, roda a cada
 * frame e faz a caixa andar junto com a pessoa e com a tela.
 */
object Motion {

    /** Deslocamento em pixels do [GrayFrame]; ok=false quando nada combina. */
    data class Shift(val dx: Float, val dy: Float, val ok: Boolean)

    private const val MAX_ERROR = 30f
    private const val MAX_DIFF = 80

    /** Movimento da tela inteira (rolagem, câmera girando). */
    fun global(prev: GrayFrame, cur: GrayFrame): Shift {
        val rx = minOf(48, prev.width / 4)
        val ry = minOf(48, prev.height / 4)
        val points = grid(rx, ry, prev.width - rx, prev.height - ry, 20, 24)
        val search = Search(prev, cur, points, 0f, 0f, 0f)
        search.window(0, 0, rx, ry, 2)
        search.window(search.x, search.y, 1, 1, 1)
        // Na dúvida, a tela está parada.
        val still = search.error(0, 0)
        if (still <= search.bestError * 1.1f + 1f) return Shift(0f, 0f, still <= MAX_ERROR)
        return search.result()
    }

    /** Movimento de uma caixa, procurando perto de [guess] e da posição atual. */
    fun box(prev: GrayFrame, cur: GrayFrame, box: Box, guess: Shift, radius: Int): Shift {
        // Só o miolo: os cantos desenhados pelo próprio app ficam de fora.
        val x0 = ((box.left + box.width * 0.2f) * prev.width).toInt()
        val x1 = ((box.right - box.width * 0.2f) * prev.width).toInt()
        val y0 = ((box.top + box.height * 0.1f) * prev.height).toInt()
        val y1 = ((box.bottom - box.height * 0.1f) * prev.height).toInt()
        val points = grid(x0, y0, maxOf(x1, x0 + 4), maxOf(y1, y0 + 6), 16, 24)
        val gx = Math.round(guess.dx)
        val gy = Math.round(guess.dy)
        val search = Search(prev, cur, points, gx.toFloat(), gy.toFloat(), 0.15f)
        search.window(gx, gy, radius, radius, 2)
        search.window(0, 0, 2, 2, 1)
        search.window(search.x, search.y, 1, 1, 1)
        return search.result()
    }

    private fun grid(x0: Int, y0: Int, x1: Int, y1: Int, nx: Int, ny: Int): IntArray {
        val cx = (x1 - x0).coerceIn(1, nx)
        val cy = (y1 - y0).coerceIn(1, ny)
        val points = IntArray(cx * cy * 2)
        var i = 0
        for (j in 0 until cy) for (k in 0 until cx) {
            points[i++] = x0 + (x1 - x0) * k / cx
            points[i++] = y0 + (y1 - y0) * j / cy
        }
        return points
    }

    private class Search(
        val prev: GrayFrame,
        val cur: GrayFrame,
        val points: IntArray,
        val gx: Float,
        val gy: Float,
        val penalty: Float
    ) {
        var x = 0
        var y = 0
        var bestCost = Float.MAX_VALUE
        var bestError = Float.MAX_VALUE
        private val reference = IntArray(points.size / 2) { prev.at(points[it * 2], points[it * 2 + 1]) }

        fun error(dx: Int, dy: Int): Float {
            var sum = 0
            for (i in reference.indices) {
                // Com teto: um risco parado por cima (as linhas do overlay) pesa pouco.
                sum += minOf(abs(cur.at(points[i * 2] + dx, points[i * 2 + 1] + dy) - reference[i]), MAX_DIFF)
            }
            return sum.toFloat() / reference.size
        }

        fun window(cx: Int, cy: Int, rx: Int, ry: Int, step: Int) {
            for (dy in cy - ry..cy + ry step step) for (dx in cx - rx..cx + rx step step) {
                val e = error(dx, dy)
                val cost = e + penalty * (abs(dx - gx) + abs(dy - gy))
                if (cost < bestCost) {
                    bestCost = cost
                    bestError = e
                    x = dx
                    y = dy
                }
            }
        }

        /** Ajuste de fração de pixel (parábola), só quando houve movimento. */
        fun result(): Shift {
            var fx = x.toFloat()
            var fy = y.toFloat()
            if (x != 0) fx += peak(error(x - 1, y), bestError, error(x + 1, y))
            if (y != 0) fy += peak(error(x, y - 1), bestError, error(x, y + 1))
            return Shift(fx, fy, bestError <= MAX_ERROR)
        }

        private fun peak(a: Float, b: Float, c: Float): Float {
            val d = a - 2 * b + c
            return if (d <= 0f) 0f else (0.5f * (a - c) / d).coerceIn(-0.5f, 0.5f)
        }
    }
}
